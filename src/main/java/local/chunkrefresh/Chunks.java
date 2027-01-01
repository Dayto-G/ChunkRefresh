package local.chunkrefresh;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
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

    /** The x of a chunk, from its key. */
    static int x(long key) { return (int) (key >> 32); }

    /** The z of a chunk, from its key. */
    static int z(long key) { return (int) key; }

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

    interface ChunkVisitor { void visit(int cx, int cz, Kind kind); }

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

    interface LocationVisitor { void visit(int location, int cx, int cz) throws IOException; }

    /** Visits the chunks that a region file has. The location says in which part of the file they are. */
    static void eachChunk(RandomAccessFile f, int rx, int rz, LocationVisitor v) throws IOException {
        byte[] head = new byte[4096];
        f.seek(0);
        f.readFully(head);
        ByteBuffer index = ByteBuffer.wrap(head);
        for (int i = 0; i < 1024; i++) {
            int location = index.getInt(i * 4);
            if (location != 0) v.visit(location, rx * 32 + (i & 31), rz * 32 + (i >> 5));
        }
    }

    /** What one set of rules found so far. */
    private static final class Seeds {
        final Rules rules;
        final long minTicks;
        final Map<Kind, Set<Long>> found = new EnumMap<>(Kind.class);
        /** Chunks with so few placed blocks that it depends on the chunks around them. */
        final Set<Long> few = ConcurrentHashMap.newKeySet();
        /** Chunks within the radius with placed blocks, because a road or a house can go on outside it. */
        final Set<Long> builtNear = ConcurrentHashMap.newKeySet();
        /** How many torches players left under the ground, also within the radius, because a cave can go on there. */
        final Map<Long, Integer> caveTorches = new ConcurrentHashMap<>();
        /** How many torches are in each generated structure. */
        final Map<String, Integer> structureTorches = new ConcurrentHashMap<>();
        final Set<Long> stairs = ConcurrentHashMap.newKeySet(), partsOfStairs = ConcurrentHashMap.newKeySet();

        Seeds(Rules rules) {
            this.rules = rules;
            minTicks = rules.minutes() > 0 ? Math.round(rules.minutes() * 60 * 20) : Long.MAX_VALUE;
            for (Kind k : Kind.values()) found.put(k, ConcurrentHashMap.newKeySet());
        }

        void add(Kind kind, int cx, int cz) { found.get(kind).add(key(cx, cz)); }

        /** Also for chunks within the radius, because what someone lit there can go on outside it. */
        void addLit(PlacedBlocks.Look look, int cx, int cz) {
            if (look.caveTorches() > 0) caveTorches.put(key(cx, cz), look.caveTorches());
            look.inStructures().forEach((structure, n) -> structureTorches.merge(structure, n, Integer::sum));
            if (look.stairs() == LitCaves.Stairs.WHOLE) stairs.add(key(cx, cz));
            if (look.stairs() == LitCaves.Stairs.PART) partsOfStairs.add(key(cx, cz));
        }

        Selection.Found withBuffers(Structures structures) {
            // A torch by itself is not a build, but torches along a road are close to each other.
            Set<Long> signs = new HashSet<>(few);
            signs.addAll(found.get(Kind.BUILT));
            signs.addAll(builtNear);
            for (long k : few) if (hasNeighbor(signs, k, 2)) found.get(Kind.BUILT).add(k);
            LitCaves.addParts(stairs, partsOfStairs);
            Set<Long> lit = found.get(Kind.LIT);
            lit.addAll(stairs);
            lit.addAll(LitCaves.find(caveTorches));
            structureTorches.forEach((structure, n) -> lit.addAll(structures.explored(structure, n)));
            Map<Long, Kind> all = new HashMap<>();
            found.forEach((kind, chunks) -> chunks.forEach(k -> all.putIfAbsent(k, kind)));
            found.forEach((kind, chunks) -> {
                boolean placed = kind == Kind.BUILT || kind == Kind.LIT;
                addWithBuffer(all, chunks, kind, placed ? rules.placedBuffer() : rules.buffer());
            });
            // Even a single torch tells the renew brush that players did something where they spent a long time.
            Set<Long> owned = new HashSet<>(few);
            owned.retainAll(found.get(Kind.PLAYED));
            found.forEach((kind, chunks) -> { if (kind != Kind.PLAYED) owned.addAll(chunks); });
            return new Selection.Found(all, owned, found.get(Kind.PLAYER));
        }
    }

    /**
     * Far chunks to keep by the rules, and unreadable ones or those holding a player or respawn point, plus a buffer. Each with its reason.
     * Reads the world once and gives one answer per set of rules. Draws all chunks if there is a terrain.
     */
    static List<Selection.Found> findProtected(Dimension dim, Path world, double[][] centers, double radius, List<Rules> rules, int threads,
                                               Terrain terrain, DoubleConsumer progress, Consumer<String> log) throws IOException {
        List<Seeds> all = rules.stream().map(Seeds::new).toList();
        Structures structures = new Structures(dim.region);
        PlacedBlocks placed = new PlacedBlocks(structures);
        List<Callable<Void>> jobs = new ArrayList<>();
        // Whatever the rules say: chunks that cannot be read have to be found, or they would be removed.
        eachRegion(dim.region, (file, rx, rz) -> jobs.add(() -> { scan(file, rx, rz, centers, radius, all, placed, terrain); return null; }));
        if (rules.stream().anyMatch(r -> r.entities() != Rules.Entities.NONE))
            eachRegion(dim.entities, (file, rx, rz) -> jobs.add(() -> {
                KeptEntities.scan(file, rx, rz, centers, radius, structures, (cx, cz, decorationsOnly) -> {
                    for (Seeds s : all) {
                        Rules.Entities entities = s.rules.entities();
                        if (entities == Rules.Entities.ALL || entities == Rules.Entities.PETS && !decorationsOnly) s.add(Kind.ENTITY, cx, cz);
                    }
                });
                return null;
            }));
        runAll(jobs, threads, progress);
        int unreadable = all.getFirst().found.get(Kind.UNREADABLE).size();
        if (unreadable > 0) log.accept(unreadable + " far chunks could not be read, or are still saved as before Minecraft 1.18, and will be kept.");
        for (double[] p : playerPositions(world, log))
            for (Seeds s : all) s.add(Kind.PLAYER, Math.floorDiv((int) Math.floor(p[0]), 16), Math.floorDiv((int) Math.floor(p[1]), 16));
        return all.stream().map(s -> s.withBuffers(structures)).toList();
    }

    private static boolean hasNeighbor(Set<Long> chunks, long k, int distance) {
        int x = x(k), z = z(k);
        for (int dx = -distance; dx <= distance; dx++)
            for (int dz = -distance; dz <= distance; dz++)
                if ((dx != 0 || dz != 0) && chunks.contains(key(x + dx, z + dz))) return true;
        return false;
    }

    private static void addWithBuffer(Map<Long, Kind> all, Set<Long> chunks, Kind kind, int buffer) {
        for (long k : chunks) {
            int x = x(k), z = z(k);
            for (int dx = -buffer; dx <= buffer; dx++)
                for (int dz = -buffer; dz <= buffer; dz++) all.putIfAbsent(key(x + dx, z + dz), kind);
        }
    }

    /** Finds the far chunks of one region file that players spent time or built in, or that cannot be read. */
    private static void scan(Path file, int rx, int rz, double[][] centers, double radius, List<Seeds> all, PlacedBlocks placed,
                             Terrain terrain) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r"); ChunkReader reader = new ChunkReader(terrain)) {
            boolean lookForBlocks = all.stream().anyMatch(s -> s.rules.looksForBlocks());
            List<long[]> todo = new ArrayList<>();   // {location, chunk x, chunk z, 1 if within the radius}
            eachChunk(f, rx, rz, (location, cx, cz) -> {
                boolean near = inside(cx, cz, centers, radius);
                if (!near || terrain != null || lookForBlocks) todo.add(new long[] {location & 0xffffffffL, cx, cz, near ? 1 : 0});
            });
            todo.sort(Comparator.comparingLong(c -> c[0]));
            reader.open(f);
            for (long[] c : todo) {
                int cx = (int) c[1], cz = (int) c[2];
                try {
                    Number t = reader.read((int) c[0], file.getParent(), cx, cz);
                    reader.draw(cx, cz);
                    boolean visited = t != null && t.longValue() > 0;
                    if (c[3] == 1) {
                        if (!visited || !lookForBlocks || !reader.sawTypicalBlock()) continue;
                        Map<String, Object> chunk = reader.tags((int) c[0], file.getParent(), cx, cz, PlacedBlocks.TAGS);
                        PlacedBlocks.Look look = placed.look(chunk, cx, cz, true, Rules.Builds.CLEAR);
                        for (Seeds s : all) {
                            if (!s.rules.looksForBlocks()) continue;
                            s.addLit(look, cx, cz);
                            if (look.found() != PlacedBlocks.Found.NOTHING) s.builtNear.add(key(cx, cz));
                        }
                        continue;
                    }
                    Map<String, Object> chunk = null;
                    PlacedBlocks.Look[] looks = new PlacedBlocks.Look[Rules.Builds.values().length];   // levels often share the answer
                    for (Seeds s : all) {
                        Rules.Builds builds = s.rules.builds();
                        boolean played = t != null && t.longValue() >= s.minTicks;
                        if (played) s.add(Kind.PLAYED, cx, cz);
                        boolean blocksCount = visited && s.rules.looksForBlocks();
                        if (builds == Rules.Builds.NONE || !reader.sawPortal() && !(blocksCount && reader.sawTypicalBlock())) continue;
                        if (chunk == null) chunk = reader.tags((int) c[0], file.getParent(), cx, cz, PlacedBlocks.TAGS);
                        if (looks[builds.ordinal()] == null) looks[builds.ordinal()] = placed.look(chunk, cx, cz, visited, builds);
                        PlacedBlocks.Look look = looks[builds.ordinal()];
                        s.addLit(look, cx, cz);
                        switch (look.found()) {
                            case PORTAL -> s.add(Kind.PORTAL, cx, cz);
                            case PLACED -> s.add(Kind.BUILT, cx, cz);
                            case FEW -> s.few.add(key(cx, cz));
                            case NOTHING -> { }
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    if (c[3] == 0) for (Seeds s : all) s.add(Kind.UNREADABLE, cx, cz);   // cannot tell, so keep it
                }
            }
        }
    }

    /** Draws the chunks in a square, {x0, z0, x1, z1} in chunks, both ends included. Gives the ones there are as {x, z}. */
    static List<int[]> draw(Dimension dim, int[] area, Terrain terrain, int threads) throws IOException {
        List<Callable<List<int[]>>> jobs = new ArrayList<>();
        eachRegion(dim.region, (file, rx, rz) -> {
            if (rx < area[0] >> 5 || rx > area[2] >> 5 || rz < area[1] >> 5 || rz > area[3] >> 5) return;
            jobs.add(() -> {
                List<int[]> there = new ArrayList<>();
                try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r"); ChunkReader reader = new ChunkReader(terrain)) {
                    reader.open(f);
                    eachChunk(f, rx, rz, (location, cx, cz) -> {
                        if (cx < area[0] || cx > area[2] || cz < area[1] || cz > area[3]) return;
                        there.add(new int[] {cx, cz});
                        try {
                            reader.read(location, file.getParent(), cx, cz);
                            reader.draw(cx, cz);
                        } catch (IOException | RuntimeException e) {
                            // stays a plain square
                        }
                    });
                }
                return there;
            });
        });
        return runAll(jobs, threads, p -> { }).stream().flatMap(List::stream).toList();
    }

    /** The size of the longest side of the world, in chunks. */
    static int longestSide(Dimension dim) throws IOException {
        int[] m = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        eachRegion(dim.region, (file, rx, rz) -> {
            m[0] = Math.min(m[0], rx); m[1] = Math.min(m[1], rz); m[2] = Math.max(m[2], rx); m[3] = Math.max(m[3], rz);
        });
        return m[2] < m[0] ? 0 : (Math.max(m[2] - m[0], m[3] - m[1]) + 1) * 32;
    }

    static <T> List<T> runAll(List<Callable<T>> jobs, int threads, DoubleConsumer progress) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(threads, Thread.ofPlatform().daemon().name("ChunkRefresh ", 1).factory());
        try {
            List<T> out = new ArrayList<>();
            for (Future<T> f : jobs.stream().map(pool::submit).toList()) {
                out.add(f.get());
                progress.accept((double) out.size() / jobs.size());
            }
            return out;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) throw io;
            throw new IOException("the work failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("the work was interrupted", e);
        } finally {
            pool.shutdownNow();
            pool.close();   // waits, so that nothing still writes after this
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

    /**
     * Drops chunks from the region, entity and poi files. Only the 8 KB index of a file is edited (the game reuses
     * the freed space); a file left with no chunks is deleted. Returns {removed, kept} terrain chunks.
     */
    static long[] trim(Dimension dim, Selection selection, boolean apply, ChunkVisitor visitor) throws IOException {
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
                        Kind kind = selection.kind(cx, cz);
                        if (terrain) visitor.visit(cx, cz, kind);
                        if (kind.stays()) { left++; continue; }
                        removed++;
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

    /**
     * The play time of a chunk in ticks, or null if it does not have one. Chunks that no game since 1.18 loaded keep everything
     * in "Level". What players built in those cannot be seen here, so one counts as unreadable unless it says that nobody was there.
     */
    static Number readPlayTime(RandomAccessFile f, int loc, Path dir, int cx, int cz) throws IOException {
        Map<String, Object> chunk = readChunk(f, loc, dir, cx, cz, Set.of("InhabitedTime", "Level"));
        if (chunk.get("Level") instanceof Map<?, ?> old && !Long.valueOf(0).equals(old.get("InhabitedTime")))
            throw new IOException("saved before Minecraft 1.18");
        return chunk.get("InhabitedTime") instanceof Number n ? n : null;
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
