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

    private Undo.Result run(String version) { return Undo.run(server, data, own, version, s -> { }); }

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
        try (Stream<Path> all = Files.walk(server)) { assertTrue(all.noneMatch(p -> p.toString().endsWith("-new"))); }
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
        assertEquals(Undo.Result.DONE_NEW_JAR, run("26.4.1"));
        assertPutBack();
        assertEquals("explored later", Files.readString(savedPresent().resolve("world/region/r.9.9.mca")));
        assertEquals("new paper, longer", Files.readString(savedPresent().resolve("paper.jar")));
        assertFalse(Files.exists(savedPresent().resolve("plugins/ChunkRefresh/undo.properties")));
        assertEquals(before, contents(backup));
        assertEquals(Undo.Result.NOTHING_PENDING, run("26.3"));
    }

    @Test void goesOnAfterAnInterruption() throws IOException {
        confirm(true);
        Path blocked = server.resolve("world/region/r.0.0.mca");
        Files.delete(blocked);
        write(blocked.resolve("in the way"), "a folder where a file must go");
        assertEquals(Undo.Result.FAILED_PARTWAY, run("26.4.1"));
        assertTrue(Files.exists(server.resolve("paper.jar")) && Files.exists(own));
        assertTrue(Files.exists(server.resolve("world/region/r.9.9.mca")), "nothing is deleted before everything is back");
        Files.delete(blocked.resolve("in the way"));
        Files.delete(blocked);
        write(server.resolve("world/level.dat.chunkrefresh-new"), "half a file");
        assertEquals(Undo.Result.DONE_NEW_JAR, run("26.3"));
        assertPutBack();
        savedPresent();
    }

    @Test void waitsForTheOldPaperIfTheBackupDoesNotBringIt() throws IOException {
        confirm(false);
        assertEquals(Undo.Result.WAITING_FOR_OLD_PAPER, run("26.4.1"));
        assertEquals("new chunks", Files.readString(server.resolve("world/region/r.0.0.mca")));
        assertEquals(Undo.Result.DONE, run("26.3"));
        assertPutBack();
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
