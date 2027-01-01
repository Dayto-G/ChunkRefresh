package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class PendingUpdateTest {
    @TempDir Path server;
    private Path data, level;

    @BeforeEach void setUp() throws IOException {
        data = Files.createDirectories(server.resolve("plugins/ChunkRefresh"));
        Files.createDirectories(server.resolve("world/region"));
        level = Files.writeString(server.resolve("world/level.dat"), "before");
        plan().save(Plan.file(data));
    }

    private Plan plan() {
        return Plan.preview(server.resolve("world"), new double[][] {{0, 0}}, 1000, Level.BALANCED.rules, server.resolve("update-backups"));
    }

    private PendingUpdate.Result run() { return PendingUpdate.run(server, data, s -> { }); }

    /** Stops the update at its very last step, so that it goes on at the next start. */
    private void failPartway() throws IOException {
        Path inTheWay = Files.createDirectories(Undo.finishedUpdate(data).resolve("x"));
        assertEquals(PendingUpdate.Result.FAILED_PARTWAY, run());
        Files.delete(inTheWay);
        Files.delete(inTheWay.getParent());
    }

    @Test void goesOnAfterAnInterruption() throws IOException {
        failPartway();
        assertEquals(PendingUpdate.Result.DONE_TRIM_ONLY, run());
        try (var all = Files.list(server.resolve("update-backups"))) { assertEquals(1, all.filter(Files::isDirectory).count()); }
    }

    /** Someone took the plugin out to get the server running, played on, and put it back. No backup holds what they built. */
    @Test void doesNotGoOnInAWorldThatWasPlayedIn() throws IOException {
        failPartway();
        Files.writeString(level, "saved again by the game");
        assertEquals(PendingUpdate.Result.SKIPPED_UNCHANGED, run());
        String told = Files.readString(data.resolve("last-result.txt"));
        assertTrue(told.startsWith("The update did NOT finish.\nReason: someone used the world") && told.contains("Backup of the server"), told);
    }

    /** Only another Paper needs a second start. */
    @Test void saysHowOftenToStartTheServer() throws IOException {
        assertFalse(waiting().contains("Start it once more"));
        plan().withPaper(new PaperBuild("26.4.1", 1, "STABLE", "", ""), "paper.jar", "new.jar").save(Plan.file(data));
        assertTrue(waiting().contains("2. Start it once more"));
    }

    private String waiting() {
        return Notices.waiting(data, "26.3", false, true).stream().map(PlainTextComponentSerializer.plainText()::serialize).collect(Collectors.joining("\n"));
    }
}
