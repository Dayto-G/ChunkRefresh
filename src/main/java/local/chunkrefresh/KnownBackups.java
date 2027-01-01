package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The backups of this server.
 *
 * @param folder where they are
 * @param last   the one from before the last update, even if it is gone. Null if there was no update
 * @param all    newest first
 */
record KnownBackups(Path folder, Path last, List<Backups.Backup> all) {
    static KnownBackups of(ChunkRefresh plugin, Path world) throws IOException {
        Path finished = Undo.finishedUpdate(plugin.getDataPath()), folder = plugin.backupFolder(), last = null;
        if (Files.exists(finished)) {
            Plan done = Plan.load(finished);
            folder = done.backups();
            last = Path.of(done.finishedBackup());
        }
        return new KnownBackups(folder, last, Backups.list(folder, ChunkRefresh.serverFolder(), world));
    }

    /** @param which a number in the list or a name, or null for the last update */
    Backups.Backup find(String which) {
        return which != null ? Backups.find(all, which) : all.stream().filter(b -> b.folder().equals(last)).findFirst().orElse(null);
    }
}
