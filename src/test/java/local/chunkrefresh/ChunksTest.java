package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ChunksTest {
    private static final double[][] ORIGIN = {{0, 0}};
    @TempDir Path server;
    private Path world;
    private Path overworld;

    @BeforeEach void createWorld() throws IOException {
        world = server.resolve("world");
        overworld = world.resolve("dimensions/minecraft/overworld");
        for (String d : new String[] {"region", "entities", "poi"}) Files.createDirectories(overworld.resolve(d));
        Files.writeString(server.resolve("paper.jar"), "old");
        // Chunks 0..31 on the x axis; 10 minutes were spent in chunk 30, and chunk 25 has an unknown format.
        for (String d : new String[] {"region", "entities", "poi"}) {
            try (RandomAccessFile f = new RandomAccessFile(overworld.resolve(d + "/r.0.0.mca").toFile(), "rw")) {
                for (int x = 0; x < 32; x++) {
                    f.seek(x * 4L);
                    f.writeInt((2 + x) << 8 | 1);
                    byte[] nbt = chunk(x == 30 ? 12000 : 40);
                    f.seek((2 + x) * 4096L);
                    f.writeInt(nbt.length + 1);
                    f.writeByte(x == 25 ? 99 : 3);
                    f.write(nbt);
                }
                f.setLength(34 * 4096L);
            }
        }
        Files.copy(overworld.resolve("region/r.0.0.mca"), overworld.resolve("region/r.5.5.mca"));
        try (RandomAccessFile f = new RandomAccessFile(overworld.resolve("region/r.5.5.mca").toFile(), "rw")) {
            f.write(new byte[4096]);
            f.seek(0);
            f.writeInt(2 << 8 | 1);
        }
    }

    private static byte[] chunk(long inhabited) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(b);
        o.writeByte(10); o.writeUTF("");
        o.writeByte(12); o.writeUTF("Heightmap"); o.writeInt(2); o.writeLong(1); o.writeLong(2);
        o.writeByte(4); o.writeUTF("InhabitedTime"); o.writeLong(inhabited);
        o.writeByte(0);
        return b.toByteArray();
    }

    private Set<Integer> chunksIn(String folder) throws IOException {
        Set<Integer> out = new TreeSet<>();
        try (RandomAccessFile f = new RandomAccessFile(overworld.resolve(folder + "/r.0.0.mca").toFile(), "r")) {
            for (int x = 0; x < 32; x++) if (f.readInt() != 0) out.add(x);
        }
        return out;
    }

    private Plan plan(String sha) {
        return new Plan(world, ORIGIN, 48, new Rules(5, 1, Rules.Builds.ALL, 1, Rules.Entities.ALL), java.util.Map.of(), server.resolve("update-backups"), "paper.jar", "new.jar", sha, "Paper", "");
    }

    @Test void keepsRadiusPlayedAndUnreadableChunksInAllThreeFolders() throws IOException {
        Path data = server.resolve("plugins/ChunkRefresh");
        Files.createDirectories(data);
        Files.writeString(data.resolve("new.jar"), "new");
        plan(SafeFiles.sha256(data.resolve("new.jar"))).save(Plan.file(data));

        assertEquals(PendingUpdate.Result.DONE_NEW_JAR, PendingUpdate.run(server, data, m -> { }));

        Set<Integer> expected = Set.of(0, 1, 2, 3, 24, 25, 26, 29, 30, 31);
        for (String d : new String[] {"region", "entities", "poi"}) assertEquals(expected, chunksIn(d), d);
        assertFalse(Files.exists(overworld.resolve("region/r.5.5.mca")), "a file with no chunks left is deleted");
        assertEquals("new", Files.readString(server.resolve("paper.jar")));
        try (var backups = Files.newDirectoryStream(server.resolve("update-backups"), Files::isDirectory)) {
            Path b = backups.iterator().next();
            assertEquals("old", Files.readString(b.resolve("paper.jar")));
            assertTrue(Files.exists(b.resolve("world/dimensions/minecraft/overworld/region/r.5.5.mca")));
        }
        assertEquals(PendingUpdate.Result.NOTHING_PENDING, PendingUpdate.run(server, data, m -> { }));
    }

    /** The road stays because of the build, and the build goes first. */
    @Test void goingOnKeepsWhatThePreviewKept() throws IOException {
        put(12, 1, "minecraft:red_bed", 1);
        put(13, 1, "minecraft:torch", 1);
        Path data = Files.createDirectories(server.resolve("plugins/ChunkRefresh"));
        Rules rules = new Rules(5, 0, Rules.Builds.CLEAR, 0, Rules.Entities.NONE);
        Plan.preview(world, ORIGIN, 48, rules, server.resolve("update-backups"))
            .withPaint(java.util.Map.of(Chunks.key(12, 0), Painting.Mark.RENEW_ALL)).save(Plan.file(data));
        Path inTheWay = Files.createDirectories(Undo.finishedUpdate(data).resolve("x"));
        assertEquals(PendingUpdate.Result.FAILED_PARTWAY, PendingUpdate.run(server, data, m -> { }));
        Set<Integer> first = chunksIn("region");
        assertTrue(first.contains(13) && !first.contains(12), first.toString());
        Files.delete(inTheWay);
        Files.delete(inTheWay.getParent());
        assertEquals(PendingUpdate.Result.DONE_TRIM_ONLY, PendingUpdate.run(server, data, m -> { }));
        assertEquals(first, chunksIn("region"));
    }

    /** A base stays for its play time already, but the renew brush must know that it is a base. */
    @Test void theRenewBrushKnowsBasesWherePlayersSpentLong() throws IOException {
        for (Level level : Level.STANDARD) {
            if (level.rules.minutes() == 0) continue;
            for (String block : new String[] {"minecraft:oak_planks", "minecraft:nether_portal", "minecraft:stone"}) {
                put(20, 600, 4, List.of(block), new long[256]);
                Selection.Found found = Chunks.findProtected(Chunks.findOverworld(world), world, ORIGIN, 48, java.util.List.of(level.rules), 1, null, p -> { }, m -> { }).getFirst();
                Selection painted = new Selection(ORIGIN, 48, found, java.util.Map.of(Chunks.key(20, 0), Painting.Mark.RENEW));
                assertEquals(PreviewMap.Kind.PLAYED, painted.byLevel(20, 0), level.toString());
                assertEquals(block.endsWith("stone") ? PreviewMap.Kind.ERASED : PreviewMap.Kind.PLAYED, painted.kind(20, 0), level + " " + block);
            }
        }
    }

    /** Gives a chunk other blocks and another play time. Each section has a place in the palette for every block, from the given height up. */
    private void put(int x, int minutes, int lowest, List<String> palette, long[]... sections) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(b);
        o.writeByte(10); o.writeUTF("");
        o.writeByte(4); o.writeUTF("InhabitedTime"); o.writeLong(minutes * 1200L);
        o.writeByte(9); o.writeUTF("sections"); o.writeByte(10); o.writeInt(sections.length);
        for (int i = 0; i < sections.length; i++) {
            o.writeByte(1); o.writeUTF("Y"); o.writeByte(lowest + i);
            o.writeByte(10); o.writeUTF("block_states");
            o.writeByte(9); o.writeUTF("palette"); o.writeByte(8); o.writeInt(palette.size());
            for (String block : palette) o.writeUTF(block);
            o.writeByte(12); o.writeUTF("data"); o.writeInt(256);
            for (long l : sections[i]) o.writeLong(l);
            o.writeByte(0); o.writeByte(0);
        }
        o.writeByte(0);
        put(x, b.toByteArray());
    }

    /** A chunk with a few of the same block in a row, in the open. */
    private void put(int x, int minutes, String block, int count) throws IOException {
        long[] data = new long[256];
        for (int i = 0; i < count; i++) data[16] |= 1L << i * 4;
        put(x, minutes, 4, List.of("minecraft:air", block), data);
    }

    /** The chunks go to the end of the file, because some are too big for their old place. */
    private void put(int x, byte[] nbt) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(overworld.resolve("region/r.0.0.mca").toFile(), "rw")) {
            int at = (int) (f.length() / 4096), sectors = Math.ceilDiv(nbt.length + 5, 4096);
            f.seek(x * 4L);
            f.writeInt(at << 8 | sectors);
            f.seek(at * 4096L);
            f.writeInt(nbt.length + 1);
            f.writeByte(3);
            f.write(nbt);
            f.setLength((at + sectors) * 4096L);
        }
    }

    /** What happens to a chunk, which the preview and the update must agree on. Only the preview draws terrain. */
    private PreviewMap.Kind kind(Rules rules, double radius, int x) throws IOException {
        PreviewMap.Kind[] out = new PreviewMap.Kind[2];
        for (int i = 0; i < 2; i++)
            out[i] = new Selection(ORIGIN, radius, Chunks.findProtected(Chunks.findOverworld(world), world, ORIGIN, radius, List.of(rules), 1,
                i == 0 ? new Terrain(4, name -> 1) : null, p -> { }, m -> { }).getFirst(), java.util.Map.of()).kind(x, 0);
        assertEquals(out[0], out[1], "the preview and the update");
        return out[0];
    }

    @Test void visitedChunksFromBefore118Stay() throws IOException {
        for (long inhabited : new long[] {0, 1, -1}) {   // -1: from before the game counted this
            byte[] now = inhabited < 0 ? new byte[] {10, 0, 0, 0} : chunk(inhabited);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(b);
            o.writeByte(10); o.writeUTF("");
            o.writeByte(10); o.writeUTF("Level"); o.write(now, 3, now.length - 3);   // without the empty name of the whole
            o.writeByte(0);
            put(20, b.toByteArray());
            // Like a chest in an old mineshaft. Keeping it would also give away on the map where that is.
            assertTrue(new Structures(overworld.resolve("region")).canHaveMade("minecraft:chest_minecart", 20, 0, 325, 20, 5));
            for (Level level : Level.STANDARD)
                assertEquals(inhabited == 0 ? PreviewMap.Kind.REMOVED : PreviewMap.Kind.UNREADABLE, kind(level.rules, 48, 20), level.toString());
        }
    }

    @Test void unreadableChunksStayWhateverTheRulesAre() throws IOException {
        assertEquals(PreviewMap.Kind.UNREADABLE, kind(new Rules(0, 1, Rules.Builds.NONE, 1, Rules.Entities.NONE), 48, 25));
    }

    @Test void roadsGoOnOutsideTheRadius() throws IOException {
        put(3, 2, "minecraft:oak_planks", 2);
        put(5, 2, "minecraft:torch", 3);
        for (double radius : new double[] {16, 48}) assertEquals(PreviewMap.Kind.BUILT, kind(Level.BALANCED.rules, radius, 5), "radius " + radius);
        put(3, 2, "minecraft:stone", 2);
        assertEquals(PreviewMap.Kind.REMOVED, kind(Level.BALANCED.rules, 48, 5), "a few torches by themselves");
    }

    /** From x 4 in chunk 19 down to the east, so that only the last 4 steps are in chunk 20. Each part has a torch. */
    @Test void stairwaysGoOnOutsideTheRadius() throws IOException {
        for (int chunk = 19; chunk <= 20; chunk++) {
            long[][] sections = new long[3][256];
            for (int x = chunk == 19 ? 4 : 0; x < (chunk == 19 ? 16 : 4); x++)
                for (int h = 0; h < 3; h++) {
                    int y = 40 - ((chunk - 19) * 16 + x - 4) + h;
                    sections[y >> 4][(y & 15) << 4 | 5] |= (x % 4 == 2 && h == 1 ? 2L : 1L) << x * 4;
                }
            put(chunk, 2, 0, List.of("minecraft:stone", "minecraft:air", "minecraft:torch"), sections);
        }
        for (double radius : new double[] {48, 19 * 16}) assertEquals(PreviewMap.Kind.LIT, kind(Level.BALANCED.rules, radius, 20), "radius " + radius);
    }

    @Test void playTimeDoesNotProtectLessAroundABase() throws IOException {
        Rules wide = new Rules(120, 0, Rules.Builds.CLEAR, 5, Rules.Entities.ALL);
        put(12, 60, "minecraft:torch", 3);
        for (int minutes : new int[] {60, 180}) {
            put(10, minutes, "minecraft:oak_planks", 2);
            assertEquals(PreviewMap.Kind.BUILT, kind(Level.BALANCED.rules, 48, 12), minutes + " minutes");
            assertEquals(PreviewMap.Kind.BUILT, kind(wide, 48, 15), minutes + " minutes");
        }
    }

    @Test void interruptedBackupsDoNotPileUpButOtherServersKeepTheirs() throws IOException {
        Path backups = server.resolve("update-backups"), note = Backups.unfinishedNote(server.resolve("plugins/ChunkRefresh"));
        for (String name : new String[] {"20260101-000000-incomplete", "20260101-000001-incomplete", "20260102-000000"}) {
            Files.createDirectories(backups.resolve(name + "/world"));
            Files.writeString(backups.resolve(name + "/world/a"), "x");
        }
        Files.createDirectories(note.getParent());
        Files.writeString(note, "20260101-000000-incomplete");
        Path first = Backups.make(server, backups, "", note, Set.of(), m -> { });
        assertFalse(Files.exists(backups.resolve("20260101-000000-incomplete")), "left by this server");
        assertTrue(Files.exists(backups.resolve("20260101-000001-incomplete/world/a")), "another server may still be busy with it");
        assertTrue(Files.exists(backups.resolve("20260102-000000/world/a")));
        assertFalse(Files.exists(note));
        assertFalse(Files.exists(first.resolve("plugins/ChunkRefresh/unfinished-backup.txt")));
        for (String bad : new String[] {"20260102-000000", "../plugins", "", "."}) {
            Files.writeString(note, bad);
            assertNotEquals(first, Backups.make(server, backups, "", note, Set.of(), m -> { }), "a name of its own, also within one second");
            assertTrue(Files.exists(backups.resolve("20260102-000000/world/a")) && Files.exists(server.resolve("paper.jar")), bad);
        }
    }

    @Test void aFailedBackupLeavesNothingBehind() throws IOException {
        Path backups = server.resolve("update-backups"), note = Backups.unfinishedNote(server.resolve("plugins/ChunkRefresh"));
        // The file disappears between listing and copying.
        assertThrows(IOException.class, () -> Backups.make(server, backups, "", note, new java.util.AbstractSet<Path>() {
            @Override public boolean contains(Object o) {
                try { if (o.toString().endsWith("paper.jar")) Files.delete((Path) o); } catch (IOException e) { throw new AssertionError(e); }
                return false;
            }
            @Override public java.util.Iterator<Path> iterator() { return java.util.Collections.emptyIterator(); }
            @Override public int size() { return 1; }
        }, m -> { }));
        try (var all = Files.list(backups)) { assertEquals(0, all.count()); }
    }

    @Test void aStopAfterTheBackupDoesNotClaimThatNothingChanged() throws IOException {
        Path data = server.resolve("plugins/ChunkRefresh");
        Files.createDirectories(data);
        Files.writeString(data.resolve("new.jar"), "new");
        plan("00").withBackup(server.resolve("update-backups/x")).save(Plan.file(data));
        java.util.List<String> log = new java.util.ArrayList<>();
        assertEquals(PendingUpdate.Result.SKIPPED_UNCHANGED, PendingUpdate.run(server, data, log::add));
        assertTrue(log.getFirst().contains("may already have removed chunks"), log.getFirst());
    }

    @Test void damagedDownloadChangesNothing() throws IOException {
        Path data = server.resolve("plugins/ChunkRefresh");
        Files.createDirectories(data);
        Files.writeString(data.resolve("new.jar"), "new");
        plan("00").save(Plan.file(data));
        assertEquals(PendingUpdate.Result.SKIPPED_UNCHANGED, PendingUpdate.run(server, data, m -> { }));
        assertEquals(32, chunksIn("region").size());
        assertEquals("old", Files.readString(server.resolve("paper.jar")));
    }

    @Test void anyCenterKeepsAChunk() {
        double[][] two = {{0, 0}, {-5000, 200}};
        assertTrue(Chunks.inside(0, 0, two, 10));
        assertTrue(Chunks.inside(-313, 12, two, 10));
        assertFalse(Chunks.inside(100, 100, two, 10));
    }

    @Test void prefersStableBuilds() {
        String b = "{\"id\":%d,\"channel\":\"%s\",\"downloads\":{\"server:default\":{\"url\":\"u\",\"checksums\":{\"sha256\":\"s\"}}}}";
        assertEquals(3, PaperBuild.pick("[" + b.formatted(9, "BETA") + "," + b.formatted(3, "STABLE") + "," + b.formatted(2, "STABLE") + "]", "1").id());
        assertEquals(9, PaperBuild.pick("[" + b.formatted(3, "ALPHA") + "," + b.formatted(9, "BETA") + "]", "1").id());
    }

    @Test void comparesVersionsByNumber() {
        assertTrue(PaperChoice.compareVersions("26.4.1", "26.4") > 0);
        assertTrue(PaperChoice.compareVersions("26.10", "26.9") > 0);
        assertEquals(0, PaperChoice.compareVersions("26.4", "26.4.0"));
    }

    /** Or a backup that failed would still grow while it is being deleted. */
    @Test void nothingIsStillWorkingAfterAFailure() {
        var busy = new java.util.concurrent.atomic.AtomicBoolean();
        var started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<Void> slow = () -> {
            busy.set(true);
            started.countDown();
            long end = System.nanoTime() + 300_000_000L;
            while (System.nanoTime() < end) Thread.onSpinWait();   // like copying a file, this does not notice an interruption
            busy.set(false);
            return null;
        };
        java.util.concurrent.Callable<Void> fails = () -> { started.await(); throw new IOException("disk full"); };
        assertThrows(IOException.class, () -> Chunks.runAll(List.of(fails, slow), 2, p -> { }));
        assertFalse(busy.get());
    }
}
