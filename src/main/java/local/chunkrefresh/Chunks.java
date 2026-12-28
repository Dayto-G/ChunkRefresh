package local.chunkrefresh;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import local.chunkrefresh.PreviewMap.Kind;

/** Decides which overworld chunks go, and removes them from the region files. */
final class Chunks {
    private Chunks() {}

    record Dimension(Path region, Path entities, Path poi) {}

    /** 26.1 and newer keep the overworld in dimensions/minecraft/overworld; older worlds keep it at the top. */
    static Dimension findOverworld(Path world) throws IOException {
        for (Path root : List.of(world.resolve("dimensions/minecraft/overworld"), world))
            if (Files.isDirectory(root.resolve("region")))
                return new Dimension(root.resolve("region"), root.resolve("entities"), root.resolve("poi"));
        throw new IOException("no overworld region folder in " + world);
    }

    static long key(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }

    /** Distance from the center to the nearest block of a chunk. */
    static boolean inside(int cx, int cz, double[] c, double radius) {
        double dx = Math.max(0, Math.max(cx * 16.0 - c[0], c[0] - (cx * 16.0 + 16)));
        double dz = Math.max(0, Math.max(cz * 16.0 - c[1], c[1] - (cz * 16.0 + 16)));
        return dx * dx + dz * dz <= radius * radius;
    }

    /** Centers are {x, z}, or {x, z, own radius}. */
    static boolean inside(int cx, int cz, double[][] centers, double radius) {
        for (double[] c : centers) if (inside(cx, cz, c, c.length > 2 ? c[2] : radius)) return true;
        return false;
    }

    static final Pattern MCA = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    interface ChunkVisitor { void visit(int cx, int cz, boolean removed); }

    interface RegionVisitor { void visit(Path file, int rx, int rz) throws IOException; }

    static void eachRegion(Path dir, RegionVisitor v) throws IOException {
        if (!Files.isDirectory(dir)) return;
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) { files = s.sorted().toList(); }
        for (Path f : files) {
            Matcher m = MCA.matcher(f.getFileName().toString());
            if (m.matches() && Files.size(f) >= 8192) v.visit(f, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
        }
    }

    /** Far chunks to keep by the rules, and unreadable ones or those holding a player or respawn point, plus a buffer. Each with its reason. */
    static Map<Long, Kind> findProtected(Dimension dim, Path world, double[][] centers, double radius, Rules rules, int threads,
                                   DoubleConsumer progress, Consumer<String> log) throws IOException {
        Map<Kind, Set<Long>> seeds = new EnumMap<>(Kind.class);
        for (Kind k : Kind.values()) seeds.put(k, new HashSet<>());
        PlacedBlocks placed = new PlacedBlocks(dim.region);
        long minTicks = rules.minutes() > 0 ? Math.round(rules.minutes() * 60 * 20) : Long.MAX_VALUE;
        List<Callable<Map<Kind, List<Long>>>> jobs = new ArrayList<>();
        Set<Long> few = ConcurrentHashMap.newKeySet();
        if (rules.minutes() > 0 || rules.builds() != Rules.Builds.NONE)
            eachRegion(dim.region, (file, rx, rz) -> jobs.add(() -> scan(file, rx, rz, centers, radius, minTicks, placed, rules.builds(), few)));
        if (rules.entities() != Rules.Entities.NONE)
            eachRegion(dim.entities, (file, rx, rz) -> jobs.add(() ->
                Map.of(Kind.ENTITY, KeptEntities.scan(file, rx, rz, centers, radius, rules.entities() == Rules.Entities.ALL ? placed : null))));
        for (Map<Kind, List<Long>> found : runAll(jobs, threads, progress)) found.forEach((k, list) -> seeds.get(k).addAll(list));
        int unreadable = seeds.get(Kind.UNREADABLE).size();
        if (unreadable > 0) log.accept(unreadable + " far chunks could not be read and will be kept.");
        // A torch by itself is not a build, but torches along a road are close to each other.
        Set<Long> signs = new HashSet<>(few);
        signs.addAll(seeds.get(Kind.BUILT));
        for (long k : few) if (hasNeighbor(signs, k, 2)) seeds.get(Kind.BUILT).add(k);
        for (double[] p : playerPositions(world, log)) seeds.get(Kind.PLAYER).add(key(Math.floorDiv((int) Math.floor(p[0]), 16), Math.floorDiv((int) Math.floor(p[1]), 16)));

        Map<Long, Kind> all = new HashMap<>();
        seeds.forEach((kind, chunks) -> chunks.forEach(k -> all.putIfAbsent(k, kind)));
        seeds.forEach((kind, chunks) -> addWithBuffer(all, chunks, kind, kind == Kind.BUILT ? rules.placedBuffer() : rules.buffer()));
        return all;
    }

    private static boolean hasNeighbor(Set<Long> chunks, long k, int distance) {
        int x = (int) (k >> 32), z = (int) k;
        for (int dx = -distance; dx <= distance; dx++)
            for (int dz = -distance; dz <= distance; dz++)
                if ((dx != 0 || dz != 0) && chunks.contains(key(x + dx, z + dz))) return true;
        return false;
    }

    private static void addWithBuffer(Map<Long, Kind> all, Set<Long> chunks, Kind kind, int buffer) {
        for (long k : chunks) {
            int x = (int) (k >> 32), z = (int) k;
            for (int dx = -buffer; dx <= buffer; dx++)
                for (int dz = -buffer; dz <= buffer; dz++) all.putIfAbsent(key(x + dx, z + dz), kind);
        }
    }

    /** Finds the far chunks of one region file that players spent time or built in, or that cannot be read. Adds the doubtful ones to "few". */
    private static Map<Kind, List<Long>> scan(Path file, int rx, int rz, double[][] centers, double radius, long minTicks,
                                              PlacedBlocks placed, Rules.Builds builds, Set<Long> few) throws IOException {
        Map<Kind, List<Long>> found = new EnumMap<>(Kind.class);
        for (Kind k : List.of(Kind.PLAYED, Kind.BUILT, Kind.PORTAL, Kind.UNREADABLE)) found.put(k, new ArrayList<>());
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r"); PlayTime reader = new PlayTime()) {
            byte[] head = new byte[4096];
            f.readFully(head);
            ByteBuffer index = ByteBuffer.wrap(head);
            List<long[]> far = new ArrayList<>();   // {location, chunk x, chunk z}
            for (int i = 0; i < 1024; i++) {
                int location = index.getInt(i * 4), cx = rx * 32 + (i & 31), cz = rz * 32 + (i >> 5);
                if (location != 0 && !inside(cx, cz, centers, radius)) far.add(new long[] {location & 0xffffffffL, cx, cz});
            }
            far.sort(Comparator.comparingLong(c -> c[0]));
            reader.open(f);
            for (long[] c : far) {
                int cx = (int) c[1], cz = (int) c[2];
                try {
                    Number t = reader.read((int) c[0], file.getParent(), cx, cz);
                    if (t != null && t.longValue() >= minTicks) {
                        found.get(Kind.PLAYED).add(key(cx, cz));
                    } else if (builds != Rules.Builds.NONE && reader.sawTypicalBlock()) {
                        Map<String, Object> chunk = readChunk(f, (int) c[0], file.getParent(), cx, cz, PlacedBlocks.TAGS);
                        switch (placed.inChunk(chunk, cx, cz, t != null && t.longValue() > 0, builds)) {
                            case PORTAL -> found.get(Kind.PORTAL).add(key(cx, cz));
                            case PLACED -> found.get(Kind.BUILT).add(key(cx, cz));
                            case FEW -> few.add(key(cx, cz));
                            case NOTHING -> { }
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    found.get(Kind.UNREADABLE).add(key(cx, cz));   // cannot tell, so keep it
                }
            }
        }
        return found;
    }

    private static <T> List<T> runAll(List<Callable<T>> jobs, int threads, DoubleConsumer progress) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(threads, Thread.ofPlatform().daemon().name("ChunkRefresh scan ", 1).factory());
        try {
            List<T> out = new ArrayList<>();
            for (Future<T> f : jobs.stream().map(pool::submit).toList()) {
                out.add(f.get());
                progress.accept((double) out.size() / jobs.size());
            }
            return out;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) throw io;
            throw new IOException("the scan failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("the scan was interrupted", e);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Where players logged out in the overworld, and where they respawn. */
    static List<double[]> playerPositions(Path world, Consumer<String> log) throws IOException {
        List<double[]> out = new ArrayList<>();
        for (Path dir : List.of(world.resolve("players/data"), world.resolve("playerdata"))) {
            if (!Files.isDirectory(dir)) continue;
            List<Path> files;
            try (Stream<Path> s = Files.list(dir)) { files = s.filter(p -> p.toString().endsWith(".dat")).toList(); }
            for (Path f : files) {
                try {
                    Map<String, Object> p = Nbt.readFile(f);
                    if (overworld(p.get("Dimension")) && p.get("Pos") instanceof List<?> l && l.size() == 3)
                        out.add(new double[] {((Number) l.get(0)).doubleValue(), ((Number) l.get(2)).doubleValue()});
                    if (p.get("respawn") instanceof Map<?, ?> r && overworld(r.get("dimension")) && r.get("pos") instanceof int[] b && b.length == 3)
                        out.add(new double[] {b[0], b[2]});
                    if (overworld(p.get("SpawnDimension")) && p.get("SpawnX") instanceof Number x && p.get("SpawnZ") instanceof Number z)
                        out.add(new double[] {x.doubleValue(), z.doubleValue()});
                } catch (IOException | RuntimeException e) {
                    log.accept("Could not read player file " + f.getFileName() + "; that player's location is not protected.");
                }
            }
        }
        return out;
    }

    static boolean overworld(Object dim) { return dim == null || "minecraft:overworld".equals(dim) || Integer.valueOf(0).equals(dim); }

    /** Protected areas outside the radius as {chunks, x, z}, largest first. */
    static List<long[]> farAreas(Set<Long> kept, double[][] centers, double radius) {
        Set<Long> left = new HashSet<>();
        for (long k : kept) if (!inside((int) (k >> 32), (int) k, centers, radius)) left.add(k);
        List<long[]> areas = new ArrayList<>();
        while (!left.isEmpty()) {
            Deque<Long> todo = new ArrayDeque<>();
            long first = left.iterator().next();
            left.remove(first);
            todo.add(first);
            long n = 0, sx = 0, sz = 0;
            while (!todo.isEmpty()) {
                long k = todo.poll();
                int x = (int) (k >> 32), z = (int) k;
                n++; sx += x; sz += z;
                for (long nb : new long[] {key(x + 1, z), key(x - 1, z), key(x, z + 1), key(x, z - 1)}) if (left.remove(nb)) todo.add(nb);
            }
            areas.add(new long[] {n, sx * 16 / n + 8, sz * 16 / n + 8});
        }
        areas.sort((a, b) -> Long.compare(b[0], a[0]));
        return areas;
    }

    /**
     * Drops chunks from the region, entity and poi files. Only the 8 KB index of a file is edited (the game reuses
     * the freed space); a file left with no chunks is deleted. Returns {removed, kept} terrain chunks.
     */
    static long[] trim(Dimension dim, double[][] centers, double radius, Map<Long, Kind> kept, boolean apply, ChunkVisitor visitor) throws IOException {
        long[] counts = new long[2];
        for (Path dir : List.of(dim.region, dim.entities, dim.poi)) {
            boolean terrain = dir.equals(dim.region);
            eachRegion(dir, (file, rx, rz) -> {
                int left = 0, removed = 0;
                byte[] head = new byte[8192];
                try (RandomAccessFile f = new RandomAccessFile(file.toFile(), apply ? "rw" : "r")) {
                    f.readFully(head);
                    ByteBuffer b = ByteBuffer.wrap(head);
                    for (int i = 0; i < 1024; i++) {
                        if (b.getInt(i * 4) == 0) continue;
                        int cx = rx * 32 + (i & 31), cz = rz * 32 + (i >> 5);
                        if (inside(cx, cz, centers, radius) || kept.containsKey(key(cx, cz))) {
                            left++;
                            if (terrain) visitor.visit(cx, cz, false);
                            continue;
                        }
                        removed++;
                        if (terrain) visitor.visit(cx, cz, true);
                        b.putInt(i * 4, 0);
                        b.putInt(4096 + i * 4, 0);
                        if (apply) Files.deleteIfExists(dir.resolve("c." + cx + "." + cz + ".mcc"));
                    }
                    if (apply && removed > 0 && left > 0) { f.seek(0); f.write(head); }
                }
                if (apply && removed > 0 && left == 0) Files.delete(file);
                if (terrain) { counts[0] += removed; counts[1] += left; }
            });
        }
        return counts;
    }

    static Map<String, Object> readChunk(RandomAccessFile f, int loc, Path dir, int cx, int cz) throws IOException {
        return readChunk(f, loc, dir, cx, cz, Set.of("InhabitedTime"));
    }

    static Map<String, Object> readChunk(RandomAccessFile f, int loc, Path dir, int cx, int cz, Set<String> tags) throws IOException {
        f.seek((loc >>> 8) * 4096L);
        int len = f.readInt(), type = f.readUnsignedByte();
        byte[] data;
        if ((type & 0x80) != 0) {
            data = Files.readAllBytes(dir.resolve("c." + cx + "." + cz + ".mcc"));
        } else {
            if (len < 1 || len > (loc & 0xff) * 4096) throw new IOException("bad chunk length");
            data = new byte[len - 1];
            f.readFully(data);
        }
        InputStream in = new ByteArrayInputStream(data);
        in = switch (type & 0x7f) {
            case 1 -> new GZIPInputStream(in);
            case 2 -> new InflaterInputStream(in);
            case 3 -> in;
            default -> throw new IOException("unsupported compression " + type);
        };
        return Nbt.readRoot(in, tags);
    }
}
