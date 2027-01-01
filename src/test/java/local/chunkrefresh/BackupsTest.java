package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BackupsTest {
    private static final String FIRST = "20260101-000000", SECOND = "20260201-000000", THIRD = "20260301-000000-before-undo", FOURTH = "20260401-000000";

    @TempDir Path server;
    private Path folder;
    private Path note;

    @BeforeEach void setUp() throws IOException {
        folder = server.resolve("update-backups");
        note = Backups.unfinishedNote(server.resolve("plugins/ChunkRefresh"));
        world(server);
        for (String name : List.of(FIRST, SECOND, THIRD, FOURTH)) backup(folder.resolve(name));
    }

    private static void backup(Path root) throws IOException {
        world(root);
        Files.createDirectories(root.resolve("plugins/ChunkRefresh"));
    }

    private static void world(Path root) throws IOException {
        Files.createDirectories(root.resolve("world"));
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(root.resolve("world/level.dat"))))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(10); out.writeUTF("Data");
            out.writeByte(10); out.writeUTF("Version");
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("26.3");
            out.writeByte(0); out.writeByte(0); out.writeByte(0);
        }
    }

    private List<Backups.Backup> all() throws IOException { return Backups.list(folder, server, server.resolve("world")); }

    private void unlock(String... names) throws IOException { for (String n : names) Backups.unlock(folder.resolve(n), server); }

    private static List<String> names(List<Backups.Backup> backups) { return backups.stream().map(Backups.Backup::name).toList(); }

    @Test void backupsFromBeforeLocksExistedStay() throws IOException {
        assertTrue(all().stream().allMatch(Backups.Backup::locked));
        assertEquals(List.of(), Backups.tooOld(all(), 1, null));
        assertEquals(List.of(), Backups.tooOldAfterNext(all(), 1));
    }

    @Test void backupsOfAnotherServerStay() throws IOException {
        for (String n : List.of(FIRST, SECOND, THIRD, FOURTH)) Backups.unlock(folder.resolve(n), Path.of("/another/server"));
        assertEquals(List.of(), Backups.tooOld(all(), 1, null));
    }

    @Test void onlyTheNewestUnlockedOnesStay() throws IOException {
        unlock(FIRST, SECOND, THIRD, FOURTH);
        assertEquals(List.of(SECOND, FIRST), names(Backups.tooOld(all(), 2, null)));
        assertEquals(List.of(), Backups.tooOld(all(), 0, null));
        Backups.lock(folder.resolve(THIRD));
        assertEquals(List.of(FIRST), names(Backups.tooOld(all(), 2, null)), "a locked one does not count");
        assertEquals(List.of(), Backups.tooOld(all(), 2, folder.resolve(FIRST)), "the last update can always be undone, whatever the clock says");
    }

    @Test void announcesWhatGoesAfterOneMoreUpdate() throws IOException {
        unlock(FIRST, SECOND, FOURTH);
        assertEquals(List.of(SECOND, FIRST), names(Backups.tooOldAfterNext(all(), 2)));
        assertEquals(List.of(FOURTH, SECOND, FIRST), names(Backups.tooOldAfterNext(all(), 1)));
        assertEquals(List.of(), Backups.tooOldAfterNext(all(), 0));
    }

    @Test void newBackupsAreUnlocked() throws IOException {
        Path made = Backups.make(server, folder, "", note, Set.of(), s -> { });
        assertEquals(made, all().getFirst().folder());
        assertFalse(all().getFirst().locked());
    }

    @Test void deletesOneBackupAndNothingElse() throws IOException {
        unlock(SECOND);
        Path outside = server.resolve("world/level.dat");
        Files.createSymbolicLink(folder.resolve(SECOND).resolve("link"), server.resolve("world"));
        Backups.delete(folder.resolve(SECOND), note);
        assertEquals(List.of(FOURTH, THIRD, FIRST), names(all()));
        try (var left = Files.list(folder)) { assertEquals(3, left.count()); }
        assertTrue(Files.exists(outside));
        assertFalse(Files.exists(note));
    }

    @Test void doesNotDeleteThroughALink() throws IOException {
        Path link = folder.resolve("20260501-000000");
        Files.createSymbolicLink(link, folder.resolve(FIRST));
        assertThrows(IOException.class, () -> Backups.delete(link, note));
        assertTrue(Files.exists(link.resolve("world/level.dat")));
    }

    @Test void finishesAnInterruptedDeleteLater() throws IOException {
        Files.createDirectories(note.getParent());
        Files.writeString(note, FIRST + "-incomplete");
        Files.move(folder.resolve(FIRST), folder.resolve(FIRST + "-incomplete"));
        assertEquals(List.of(FOURTH, THIRD, SECOND), names(all()));
        Backups.delete(folder.resolve(SECOND), note);
        assertFalse(Files.exists(folder.resolve(FIRST + "-incomplete")));
    }

    @Test void skipsItselfWhenLinksLeadToIt(@TempDir Path tmp) throws IOException {
        Path server = Files.createDirectories(tmp.resolve("server"));
        Files.writeString(server.resolve("a"), "a");
        Path alias = Files.createSymbolicLink(tmp.resolve("alias"), server);
        Path made = Backups.make(server, alias.resolve("update-backups"), "", tmp.resolve("note"), Set.of(), s -> { });
        assertTrue(Files.exists(made.resolve("a")));
        assertFalse(Files.exists(made.resolve("update-backups")));
    }

    /** After someone changed backup-folder. What a backup leaves out, an undo must not delete. */
    @Test void leavesOlderBackupFoldersAlone(@TempDir Path disk) throws IOException {
        unlock(FIRST);
        Path data = Files.createDirectories(server.resolve("plugins/ChunkRefresh"));
        Files.createDirectories(server.resolve("world/region"));
        Path made = Backups.make(server, disk, "", note, Set.of(), s -> { });
        assertTrue(Files.exists(made.resolve("world/level.dat")));
        try (var copied = Files.list(made.resolve("update-backups"))) { assertEquals(0, copied.count()); }
        new Undo(made, server.resolve("world"), "26.3", true, disk, "").save(Undo.file(data));
        assertEquals(Undo.Result.DONE, Undo.run(server, data, Files.createFile(data.resolve("own.jar")), null, "26.3", s -> { }));
        assertEquals(List.of(FOURTH, THIRD, SECOND, FIRST), names(all()));
        assertFalse(all().getLast().locked());
    }

    /** Someone can copy a backup there to put it back by hand, or run the server from a backup. */
    @Test void aBackupInTheServerFolderDoesNotHideTheServer(@TempDir Path tmp) throws IOException {
        Path server = tmp.resolve(SECOND);
        backup(server);
        backup(server.resolve(FIRST));
        Path made = Backups.make(server, server.resolve("update-backups"), "", note, Set.of(), s -> { });
        assertTrue(Files.exists(made.resolve("world/level.dat")));
        assertFalse(Files.exists(made.resolve(FIRST)));
    }
}
