package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The backups of this server.
 *
 * @param folder where they are. After the server folder was moved, that is no longer where the last update put them
 * @param last   the one from before the last update, even if it is gone. Null if there was no update
 * @param all    newest first
 */
record KnownBackups(Path folder, Path last, List<Backups.Backup> all) {
    static KnownBackups of(ChunkRefresh plugin, Path world) throws IOException {
        Path finished = Undo.finishedUpdate(plugin.getDataPath()), planned = Plan.file(plugin.getDataPath()), folder = plugin.backupFolder(), last = null;
        if (Files.exists(finished)) {
            Plan done = Plan.load(finished);
            if (done.world().equals(world)) folder = done.backups();
            last = folder.resolve(Path.of(done.finishedBackup()).getFileName());
        }
        if (Files.exists(planned)) {   // what that will delete was just announced, and can still be locked
            Plan next = Plan.load(planned);
            if (next.world().equals(world)) folder = next.backups();
        }
        return new KnownBackups(folder, last, Backups.list(folder, ChunkRefresh.serverFolder(), world));
    }

    /** @param which a number in the list or a name, or null for the last update */
    Backups.Backup find(String which) {
        return which != null ? Backups.find(all, which) : all.stream().filter(b -> b.folder().equals(last)).findFirst().orElse(null);
    }
}
