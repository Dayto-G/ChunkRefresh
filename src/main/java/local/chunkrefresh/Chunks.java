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
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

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

    static boolean inside(int cx, int cz, double[][] centers, double radius) {
        for (double[] c : centers) if (inside(cx, cz, c, radius)) return true;
        return false;
    }

    static final Pattern MCA = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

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

    /** Far chunks to keep: played in, unreadable, or holding a player or respawn point, plus a buffer. */
    static Set<Long> findProtected(Dimension dim, Path world, double[][] centers, double radius, double minutes, int buffer, Consumer<String> log) throws IOException {
        Set<Long> seeds = new HashSet<>();
        int[] unreadable = {0};
        long minTicks = Math.round(minutes * 60 * 20);
        if (minutes > 0) {
            eachRegion(dim.region, (file, rx, rz) -> {
                try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
                    int[] loc = new int[1024];
                    for (int i = 0; i < 1024; i++) loc[i] = f.readInt();
                    for (int i = 0; i < 1024; i++) {
                        int cx = rx * 32 + (i & 31), cz = rz * 32 + (i >> 5);
                        if (loc[i] == 0 || inside(cx, cz, centers, radius)) continue;
                        try {
                            Object t = readChunk(f, loc[i], file.getParent(), cx, cz).get("InhabitedTime");
                            if (t instanceof Number n && n.longValue() >= minTicks) seeds.add(key(cx, cz));
                        } catch (IOException | RuntimeException e) {
                            seeds.add(key(cx, cz));   // cannot tell, so keep it
                            unreadable[0]++;
                        }
                    }
                }
            });
        }
        if (unreadable[0] > 0) log.accept(unreadable[0] + " far chunks could not be read and will be kept.");
        for (double[] p : playerPositions(world, log)) seeds.add(key(Math.floorDiv((int) Math.floor(p[0]), 16), Math.floorDiv((int) Math.floor(p[1]), 16)));

        Set<Long> all = new HashSet<>();
        for (long k : seeds) {
            int x = (int) (k >> 32), z = (int) k;
            for (int dx = -buffer; dx <= buffer; dx++)
                for (int dz = -buffer; dz <= buffer; dz++) all.add(key(x + dx, z + dz));
        }
        return all;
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
    static long[] trim(Dimension dim, double[][] centers, double radius, Set<Long> kept, boolean apply) throws IOException {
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
                        if (inside(cx, cz, centers, radius) || kept.contains(key(cx, cz))) { left++; continue; }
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

    static Map<String, Object> readChunk(RandomAccessFile f, int loc, Path dir, int cx, int cz) throws IOException {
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
        return Nbt.readRoot(in, Set.of("InhabitedTime"));
    }
}
