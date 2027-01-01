package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class UndoTest {
    @TempDir Path server;
    private Path data;
    private Path backup;
    private Path own;

    @BeforeEach void setUp() throws IOException {
        data = server.resolve("plugins/ChunkRefresh");
        backup = server.resolve("update-backups/20260101-000000");
        own = server.resolve("plugins/ChunkRefresh-9.jar");
        for (Path root : List.of(server, backup)) {
            boolean old = root.equals(backup);
            write(root.resolve("paper.jar"), old ? "old paper" : "new paper, longer");
            write(root.resolve("world/region/r.0.0.mca"), old ? "old chunks" : "new chunks");
            write(root.resolve("plugins/Other/config.yml"), old ? "old" : "changed");
            write(root.resolve("plugins/ChunkRefresh/keep.yml"), old ? "old list" : "new list");
            write(root.resolve("logs/latest.log"), old ? "old log" : "new log");
        }
        write(backup.resolve("world/region/r.5.5.mca"), "removed by the update");
        write(backup.resolve("plugins/ChunkRefresh/pending.properties"), "would start the update again");
        write(server.resolve("world/region/r.9.9.mca"), "explored later");
        write(server.resolve("plugins/Added.jar"), "added later");
        write(server.resolve("plugins/ChunkRefresh/finished.properties"), "x");
        plugin(own);
        plugin(backup.resolve("plugins/ChunkRefresh-1.jar"));
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static void plugin(Path jar) throws IOException {
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(jar))) {
            z.putNextEntry(new ZipEntry("paper-plugin.yml"));
            z.write("name: ChunkRefresh\nversion: 1\n".getBytes());
        }
    }

    private void confirm(boolean bringsPaper) throws IOException {
        new Undo(backup, server.resolve("world"), "26.3", bringsPaper, server.resolve("update-backups"), "").save(Undo.file(data));
    }

    private Undo.Result run(String version) { return Undo.run(server, data, own, server.resolve("paper.jar"), version, s -> { }); }

    private void assertPutBack() throws IOException {
        assertEquals("old paper", Files.readString(server.resolve("paper.jar")));
        assertEquals("old chunks", Files.readString(server.resolve("world/region/r.0.0.mca")));
        assertEquals("removed by the update", Files.readString(server.resolve("world/region/r.5.5.mca")));
        assertEquals("old", Files.readString(server.resolve("plugins/Other/config.yml")));
        assertFalse(Files.exists(server.resolve("world/region/r.9.9.mca")));
        assertFalse(Files.exists(server.resolve("plugins/Added.jar")));
        // This plugin and its own files stay as they are, and the update must not run again.
        assertTrue(Files.exists(own));
        assertFalse(Files.exists(server.resolve("plugins/ChunkRefresh-1.jar")));
        assertEquals("new list", Files.readString(data.resolve("keep.yml")));
        assertFalse(Files.exists(Plan.file(data)));
        assertFalse(Files.exists(Undo.file(data)));
        assertEquals("new log", Files.readString(server.resolve("logs/latest.log")));
        try (Stream<Path> all = Files.walk(server)) { assertTrue(all.noneMatch(p -> p.toString().endsWith("-new") && !p.startsWith(server.resolve("update-backups")))); }
    }

    private Path savedPresent() throws IOException {
        try (Stream<Path> all = Files.list(server.resolve("update-backups"))) {
            List<Path> saved = all.filter(p -> p.toString().endsWith("-before-undo")).toList();
            assertEquals(1, saved.size());
            return saved.getFirst();
        }
    }

    @Test void putsEverythingBackAndSavesThePresent() throws IOException {
        TreeMap<Path, String> before = contents(backup);
        confirm(true);
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        assertPutBack();
        assertEquals("explored later", Files.readString(savedPresent().resolve("world/region/r.9.9.mca")));
        assertEquals("new paper, longer", Files.readString(savedPresent().resolve("paper.jar")));
        assertFalse(Files.exists(savedPresent().resolve("plugins/ChunkRefresh/undo.properties")));
        assertEquals(before, contents(backup));
        assertEquals(Undo.Result.NOTHING_PENDING, run("26.3"));
    }

    @Test void goesOnAfterAnInterruption() throws IOException {
        confirm(true);
        Path blocked = server.resolve("world/region/r.0.0.mca.chunkrefresh-new");
        write(blocked.resolve("in the way"), "a folder where the copy must go");
        assertEquals(Undo.Result.FAILED_PARTWAY, run("26.4.1"));
        assertTrue(Files.exists(server.resolve("paper.jar")) && Files.exists(own));
        assertTrue(Files.exists(server.resolve("world/region/r.9.9.mca")), "nothing is deleted before everything is back");
        Files.delete(blocked.resolve("in the way"));
        Files.delete(blocked);
        write(server.resolve("world/level.dat.chunkrefresh-new"), "half a file");
        assertEquals(Undo.Result.DONE, run("26.3"));
        assertPutBack();
        savedPresent();
    }

    /** Someone took the plugin out to get the server running, played on, and put it back. No backup holds what they built. */
    @Test void doesNotGoOnInAWorldThatWasPlayedIn() throws IOException {
        write(server.resolve("world/level.dat"), "26.4.1");
        write(backup.resolve("world/level.dat"), "26.3");
        confirm(true);
        Path blocked = server.resolve("world/region/r.0.0.mca.chunkrefresh-new/in the way");
        write(blocked, "x");
        assertEquals(Undo.Result.FAILED_PARTWAY, run("26.4.1"));
        Files.delete(blocked);
        Files.delete(blocked.getParent());
        write(server.resolve("world/level.dat"), "saved again by the game");
        write(server.resolve("world/region/r.7.7.mca"), "built since");
        assertEquals(Undo.Result.SKIPPED_UNCHANGED, run("26.4.1"));
        assertEquals("built since", Files.readString(server.resolve("world/region/r.7.7.mca")));
        String told = Files.readString(data.resolve("last-result.txt"));
        assertTrue(told.startsWith("The undo did NOT finish.\nReason: someone used the world") && told.contains(savedPresent().toString()), told);
    }

    @Test void putsBackAFileWhereAFolderIsNowAndTheOtherWayRound() throws IOException {
        write(backup.resolve("plugins/Other/data"), "a file");
        write(server.resolve("plugins/Other/data/x.yml"), "now a folder");
        write(backup.resolve("plugins/Other/store/x.yml"), "a folder");
        write(server.resolve("plugins/Other/store"), "now a file");
        confirm(true);
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        assertEquals("a file", Files.readString(server.resolve("plugins/Other/data")));
        assertEquals("a folder", Files.readString(server.resolve("plugins/Other/store/x.yml")));
    }

    /** People share a folder between plugins, or with a web server. Deleting through such a link would empty the real one. */
    @Test void deletesNothingBehindALinkToAFolder(@TempDir Path website) throws IOException {
        write(website.resolve("index.html"), "site");
        for (Path root : List.of(server, backup)) write(root.resolve("plugins/Other/shared/house"), "house");
        write(backup.resolve("plugins/Replaced/own"), "a folder of its own back then");
        Files.createSymbolicLink(server.resolve("plugins/web"), website);
        for (String name : List.of("Added", "Replaced")) Files.createSymbolicLink(server.resolve("plugins/" + name), Path.of("Other/shared"));
        confirm(true);
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        assertEquals("site", Files.readString(website.resolve("index.html")));
        assertEquals("house", Files.readString(server.resolve("plugins/Other/shared/house")));
        assertEquals("a folder of its own back then", Files.readString(server.resolve("plugins/Replaced/own")));
        assertFalse(Files.exists(server.resolve("plugins/web")) || Files.exists(server.resolve("plugins/Added")));
    }

    /** Backups hold the files and not the link, so this folder is in there twice. */
    @Test void keepsALinkToAFolderThatWasThereBefore() throws IOException {
        Path link = server.resolve("plugins/link");
        Files.createSymbolicLink(link, Path.of("Other"));
        write(backup.resolve("plugins/link/config.yml"), "old");
        Files.setLastModifiedTime(backup.resolve("plugins/link/config.yml"), Files.getLastModifiedTime(backup.resolve("plugins/Other/config.yml")));
        write(server.resolve("plugins/Other/added.yml"), "added later");
        confirm(true);
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        assertTrue(Files.isSymbolicLink(link));
        assertEquals("old", Files.readString(link.resolve("config.yml")));
        assertFalse(Files.exists(server.resolve("plugins/Other/added.yml")));
    }

    /** The disk with the backups can be gone for a while. A server that starts then would open half of the old world. */
    @Test void waitsForTheDiskOfTheBackups() throws IOException {
        confirm(true);
        Path blocked = server.resolve("world/region/r.0.0.mca.chunkrefresh-new/in the way");
        write(blocked, "x");
        assertEquals(Undo.Result.FAILED_PARTWAY, run("26.4.1"));
        Files.delete(blocked);
        Files.delete(blocked.getParent());
        Files.move(server.resolve("update-backups"), server.resolve("unplugged"));
        assertEquals(Undo.Result.FAILED_PARTWAY, run("26.4.1"));
        Files.move(server.resolve("unplugged"), server.resolve("update-backups"));
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        assertPutBack();
    }

    @Test void keepsThisPluginIfThePluginsFolderIsALink() throws IOException {
        Files.move(server.resolve("plugins"), server.resolve("shared"));
        Files.createSymbolicLink(server.resolve("plugins"), Path.of("shared"));
        write(backup.resolve("shared/ChunkRefresh/keep.yml"), "old list");
        confirm(true);
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        assertTrue(Files.exists(own));
        assertEquals("new list", Files.readString(data.resolve("keep.yml")));
    }

    @Test void putsBackThePluginsOfAServerWithinTheServer() throws IOException {
        for (Path root : List.of(server, backup)) {
            Files.createDirectories(root.resolve("creative/plugins"));
            plugin(root.resolve("creative/plugins/ChunkRefresh-1.jar"));
        }
        confirm(true);
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        assertTrue(Files.exists(server.resolve("creative/plugins/ChunkRefresh-1.jar")));
    }

    /** Docker can mount one file by itself. Only works with the right to mount something. */
    @Test void changesAFileThatIsMountedByItself() throws Exception {
        Path file = server.resolve("plugins/Other/config.yml"), real = server.resolve("real.yml");
        write(real, "changed");
        org.junit.jupiter.api.Assumptions.assumeTrue(system("mount", "--bind", real.toString(), file.toString()));
        try {
            confirm(true);
            assertEquals(Undo.Result.DONE, run("26.4.1"));
            assertEquals("old", Files.readString(file));
        } finally {
            system("umount", file.toString());
        }
    }

    private static boolean system(String... command) throws InterruptedException {
        try {
            return new ProcessBuilder(command).start().waitFor() == 0;
        } catch (IOException e) {
            return false;   // no such program
        }
    }

    /** Someone can choose "at the next restart" and change how the server starts before that. */
    @Test void neverDeletesAStartJarChosenAfterPlanning() throws IOException {
        Path start = server.resolve("paper-new.jar");
        confirm(true);
        write(start, "newer");
        assertEquals(Undo.Result.DONE, Undo.run(server, data, own, start, "26.4.1", s -> { }));
        assertEquals("newer", Files.readString(start));
    }

    @Test void waitsForTheOldPaperIfTheBackupDoesNotBringIt() throws IOException {
        confirm(false);
        assertEquals(Undo.Result.WAITING_FOR_OLD_PAPER, run("26.4.1"));
        assertEquals("new chunks", Files.readString(server.resolve("world/region/r.0.0.mca")));
        assertEquals(Undo.Result.DONE, Undo.run(server, data, own, null, "26.3", s -> { }));
        assertPutBack();
    }

    /** Paper's own file names hold the build number, so after an update by hand the backup has a jar with another name. */
    @Test void neverDeletesTheJarThatStartsTheServer() throws IOException {
        Path start = server.resolve("paper-26.3-279.jar");
        write(start, "newer build");
        confirm(false);
        assertEquals(Undo.Result.DONE, Undo.run(server, data, own, start, "26.3", s -> { }));
        assertEquals("newer build", Files.readString(start));
        assertPutBack();
    }

    /** Many people start the server through a link, such as paper.jar, and point it to a newer file by hand. */
    @Test void neverDeletesWhatALinkedJarPointsTo() throws IOException {
        Path newer = server.resolve("paper-26.3-279.jar"), link = server.resolve("paper.jar");
        for (boolean bringsPaper : new boolean[] {true, false}) {
            write(newer, "newer build");
            Files.deleteIfExists(link);
            Files.createSymbolicLink(link, newer.getFileName());
            confirm(bringsPaper);
            assertEquals(Undo.Result.DONE, run("26.3"));
            assertEquals(bringsPaper ? "old paper" : "newer build", Files.readString(link));
        }
    }

    @Test void changesWhatALinkOutOfTheServerPointsTo(@TempDir Path shared) throws IOException {
        Path real = shared.resolve("config.yml"), link = server.resolve("plugins/Other/config.yml");
        write(real, "changed, and shared");
        Files.delete(link);
        Files.createSymbolicLink(link, real);
        confirm(true);
        run("26.4.1");
        assertTrue(Files.isSymbolicLink(link));
        assertEquals("old", Files.readString(real));
    }

    @Test void leavesAloneWhatABackupCannotHold() throws IOException {
        Path link = Files.createSymbolicLink(server.resolve("console"), Path.of("not-there"));
        confirm(true);
        run("26.4.1");
        assertTrue(Files.isSymbolicLink(link));
    }

    /** What is not in the backup only goes at the end, so until then there must be room for both. */
    @Test void asksForEnoughRoom() throws IOException {
        long free = Files.getFileStore(server).getUsableSpace(), half = (long) (free * 0.55);
        for (Path f : List.of(server.resolve("world/region/r.8.8.mca"), backup.resolve("world/region/r.7.7.mca"))) setLength(f, half);
        assertTrue(assertThrows(IOException.class, () -> Undo.checkSpace(server, backup, server.resolve("update-backups")))
            .getMessage().startsWith("not enough free disk space"));
    }

    /** With the backups on a disk of their own, the disk of the server only needs room for what the backup adds. */
    @Test void countsEachDiskByItself() throws IOException {
        Path otherDisk = Path.of("/dev/shm");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isWritable(otherDisk) && !Files.getFileStore(otherDisk).equals(Files.getFileStore(server)));
        long room = Math.min(Files.getFileStore(server).getUsableSpace(), Files.getFileStore(otherDisk).getUsableSpace());
        setLength(server.resolve("world/region/r.8.8.mca"), (long) (room * 0.6));
        setLength(backup.resolve("world/region/r.7.7.mca"), (long) (room * 0.6));
        Undo.checkSpace(server, backup, otherDisk);
    }

    private static void setLength(Path file, long length) throws IOException {
        try (var big = new java.io.RandomAccessFile(file.toFile(), "rw")) { big.setLength(length); }   // takes no real room
    }

    /** The console is easy to miss, so the game has to say it too. */
    @Test void tellsWhatIsPlannedAndHowItWent() throws IOException {
        assertEquals("", waiting("26.4.1", true));
        confirm(true);
        assertTrue(waiting("26.4.1", true).contains("back to Minecraft 26.3. It has not happened yet.") && waiting("26.4.1", true).contains("does the rest by itself"));
        assertTrue(waiting("26.4.1", false).contains("2. Start it once more"));
        run("26.4.1");
        assertEquals("", waiting("26.3", true));
        assertTrue(Files.readString(data.resolve("last-result.txt")).startsWith("The undo worked! You are back on Minecraft 26.3."));
        confirm(false);
        assertTrue(waiting("26.4.1", true).contains("Choose 26.3 there, then restart"));
        Files.move(backup, server.resolve("elsewhere"));
        run("26.3");
        assertTrue(Files.readString(data.resolve("last-result.txt")).startsWith("The undo did NOT happen. Nothing was changed.\nReason: the backup is gone"));
    }

    private String waiting(String running, boolean alone) {
        return Notices.waiting(data, running, alone, true).stream().map(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()::serialize).collect(java.util.stream.Collectors.joining("\n"));
    }

    @Test void waitsForAServerThatIsStillClosing() throws Exception {
        Path lock = server.resolve("world/session.lock");
        write(lock, "x");
        java.nio.channels.FileChannel old = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE);
        old.lock();
        Thread closing = new Thread(() -> { try { Thread.sleep(1500); old.close(); } catch (Exception e) { throw new AssertionError(e); } });
        closing.start();
        confirm(true);
        assertEquals(Undo.Result.DONE, run("26.4.1"));
        closing.join();
    }

    @Test void listsWholeBackupsNewestFirst() throws IOException {
        Path folder = server.resolve("list");
        for (String[] b : new String[][] {{"20261228-101500", "26.3"}, {"20261229-144439", "26.4.1"}, {"20261229-171944-before-undo", "26.4.1"}, {"20261229-180000-incomplete", "26.4.1"}, {"mine", "26.3"}}) {
            Files.createDirectories(folder.resolve(b[0] + "/world"));
            try (var out = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(Files.newOutputStream(folder.resolve(b[0] + "/world/level.dat"))))) {
                out.writeByte(10); out.writeUTF("");
                out.writeByte(10); out.writeUTF("Data");
                out.writeByte(10); out.writeUTF("Version");
                out.writeByte(8); out.writeUTF("Name"); out.writeUTF(b[1]);
                out.writeByte(0); out.writeByte(0); out.writeByte(0);
            }
        }
        Files.createDirectories(folder.resolve("20261227-000000/other-world"));
        List<Backups.Backup> all = Backups.list(folder, server, server.resolve("world"));
        assertEquals(List.of("29 Dec 2026, 17:19, Minecraft 26.4.1, before an undo", "29 Dec 2026, 14:44, Minecraft 26.4.1, before an update", "28 Dec 2026, 10:15, Minecraft 26.3, before an update"),
            all.stream().map(Backups.Backup::describe).toList());
        assertEquals("20261228-101500", Backups.find(all, "3").name());
        assertEquals("26.3", Backups.find(all, "20261228-101500").version());
        assertNull(Backups.find(all, "4"));
        assertNull(Backups.find(all, "../mine"));
    }

    @Test void changesNothingIfTheBackupHasNoLand() throws IOException {
        confirm(true);
        Files.move(backup.resolve("world/region"), backup.resolve("world/elsewhere"));
        assertEquals(Undo.Result.SKIPPED_UNCHANGED, run("26.4.1"));
        assertTrue(Files.exists(server.resolve("world/region/r.9.9.mca")));
    }

    @Test void changesNothingWithoutTheBackup() throws IOException {
        confirm(true);
        Files.move(backup, server.resolve("elsewhere"));
        assertEquals(Undo.Result.SKIPPED_UNCHANGED, run("26.4.1"));
        assertEquals("new chunks", Files.readString(server.resolve("world/region/r.0.0.mca")));
        assertFalse(Files.exists(Undo.file(data)));
    }

    private static TreeMap<Path, String> contents(Path root) throws IOException {
        TreeMap<Path, String> out = new TreeMap<>();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> all = Files.walk(root)) { all.filter(Files::isRegularFile).forEach(files::add); }
        for (Path f : files) out.put(root.relativize(f), new String(Files.readAllBytes(f), java.nio.charset.StandardCharsets.ISO_8859_1));
        return out;
    }
}
