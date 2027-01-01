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

    /** A base stays for its play time already, but the renew brush must know that it is a base. */
    @Test void theRenewBrushKnowsBasesWherePlayersSpentLong() throws IOException {
        for (Level level : Level.STANDARD) {
            if (level.rules.minutes() == 0) continue;
            for (String block : new String[] {"minecraft:oak_planks", "minecraft:nether_portal", "minecraft:stone"}) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream o = new DataOutputStream(b);
                o.writeByte(10); o.writeUTF("");
                o.writeByte(4); o.writeUTF("InhabitedTime"); o.writeLong(20 * 60 * 600);
                o.writeByte(9); o.writeUTF("sections"); o.writeByte(10); o.writeInt(1);
                o.writeByte(1); o.writeUTF("Y"); o.writeByte(4);
                o.writeByte(10); o.writeUTF("block_states");
                o.writeByte(9); o.writeUTF("palette"); o.writeByte(8); o.writeInt(1); o.writeUTF(block);
                o.writeByte(0); o.writeByte(0); o.writeByte(0);
                try (RandomAccessFile f = new RandomAccessFile(overworld.resolve("region/r.0.0.mca").toFile(), "rw")) {
                    f.seek((2 + 20) * 4096L);
                    f.writeInt(b.size() + 1);
                    f.writeByte(3);
                    f.write(b.toByteArray());
                }
                Selection.Found found = Chunks.findProtected(Chunks.findOverworld(world), world, ORIGIN, 48, java.util.List.of(level.rules), 1, null, p -> { }, m -> { }).getFirst();
                Selection painted = new Selection(ORIGIN, 48, found, java.util.Map.of(Chunks.key(20, 0), Painting.Mark.RENEW));
                assertEquals(PreviewMap.Kind.PLAYED, painted.byLevel(20, 0), level.toString());
                assertEquals(block.endsWith("stone") ? PreviewMap.Kind.ERASED : PreviewMap.Kind.PLAYED, painted.kind(20, 0), level + " " + block);
            }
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
