package local.chunkrefresh;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Carries out a confirmed plan. Runs at server start, before any world is loaded. */
final class PendingUpdate {
    enum Result { NOTHING_PENDING, SKIPPED_UNCHANGED, DONE_TRIM_ONLY, DONE_NEW_JAR, FAILED_PARTWAY }

    private static final int WAIT_SECONDS = 60;

    private PendingUpdate() {}

    static Result run(Path server, Path dataFolder, Consumer<String> log) {
        Path file = Plan.file(dataFolder);
        if (!Files.exists(file)) return Result.NOTHING_PENDING;
        Plan plan = null;
        boolean goesOn = false;
        try {
            plan = Plan.load(file);
            goesOn = !plan.finishedBackup().isEmpty();
            waitUntilUnused(plan.world(), log);
            if (!plan.jar().isEmpty() && !SafeFiles.sha256(dataFolder.resolve(plan.newJar())).equalsIgnoreCase(plan.sha256()))
                throw new IOException("the downloaded Paper jar is damaged");
            Chunks.findOverworld(plan.world());
            if (!goesOn) {
                Path backup = Backups.make(server, plan.backups(), "", Backups.unfinishedNote(dataFolder), Set.of(file.toAbsolutePath()), log);
                Chunks.findOverworld(backup.resolve(server.relativize(plan.world())));   // never remove what is not in the backup
                plan = plan.withBackup(backup);
                plan.save(file);
            } else {
                checkNotPlayedSince(server, plan.world(), List.of(Path.of(plan.finishedBackup())));
            }
        } catch (IOException | RuntimeException e) {
            boolean unchanged = plan == null || plan.finishedBackup().isEmpty();
            String partly = unchanged ? "" : "\nAn earlier start may already have removed chunks. Backup of the server before the update: "
                + plan.finishedBackup();
            log.accept((unchanged ? "UPDATE CANCELLED, nothing was changed: " : "UPDATE STOPPED: ") + e + partly);
            Notices.keep(dataFolder, (unchanged ? "The update did NOT happen." : "The update did NOT finish.") + "\nReason: " + Notices.reason(e)
                + partly + "\nSolve that, then run /chunkrefresh preview and choose again.");
            try {
                Files.move(file, file.resolveSibling("cancelled.properties"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e2) {
                log.accept("Delete " + file + " by hand, or the update is tried again at the next start.");
            }
            return Result.SKIPPED_UNCHANGED;
        }
        try {
            checkThere(Path.of(plan.finishedBackup()));
            Chunks.Dimension dim = Chunks.findOverworld(plan.world());
            log.accept("Finding chunks to remove...");
            // An earlier start may have removed a build already, and then what stays because of that build would go too. The backup still has it.
            Path whole = goesOn ? Path.of(plan.finishedBackup()).resolve(server.relativize(plan.world())) : plan.world();
            Selection.Found kept = Chunks.findProtected(Chunks.findOverworld(whole), whole, plan.centers(), plan.radius(), List.of(plan.rules()),
                Math.clamp(Runtime.getRuntime().availableProcessors(), 1, 8), null, ScanProgress.lines(log, 5000), log).getFirst();   // nobody is playing yet
            checkThere(Path.of(plan.finishedBackup()));   // a disk that dropped out looks like a world with nothing to keep
            long[] n = Chunks.trim(dim, new Selection(plan.centers(), plan.radius(), kept, plan.painted()), true, (x, z, kind) -> { });
            log.accept("Removed " + n[0] + " chunks, kept " + n[1] + ".");
            if (!plan.jar().isEmpty()) {
                Path downloaded = dataFolder.resolve(plan.newJar());
                SafeFiles.replace(server.resolve(plan.jar()), tmp -> Files.copy(downloaded, tmp, StandardCopyOption.REPLACE_EXISTING));
                log.accept("Installed " + plan.label() + " as " + plan.jar() + ".");
            }
            Files.writeString(Backups.cleanUpNote(dataFolder), "The next start deletes old backups, once the server runs.");
            Files.move(file, Undo.finishedUpdate(dataFolder), StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(Painting.file(dataFolder));   // it was about the land of before
            if (!plan.newJar().isEmpty()) Files.deleteIfExists(dataFolder.resolve(plan.newJar()));
            log.accept("Backup of the server before the update: " + plan.finishedBackup());
            Notices.keep(dataFolder, "The update worked!" + (plan.jar().isEmpty() ? "" : " This is now " + plan.label() + ".") + "\n"
                + n[0] + " chunks become new land when someone goes there, " + n[1] + " stayed.\nNot happy with it? /chunkrefresh undo");
            return plan.jar().isEmpty() ? Result.DONE_TRIM_ONLY : Result.DONE_NEW_JAR;
        } catch (IOException | RuntimeException e) {
            log.accept("UPDATE FAILED PARTWAY: " + e);
            log.accept("The next start tries again. To give up, delete " + file + " and put the backup back by hand: " + plan.finishedBackup());
            return Result.FAILED_PARTWAY;
        }
    }

    /**
     * Going on with work that stopped halfway is only safe while the world is as it was. Someone can have taken the plugin out
     * and played on, and no backup holds that.
     */
    static void checkNotPlayedSince(Path server, Path world, List<Path> backups) throws IOException {
        if (!backups.stream().allMatch(Files::isDirectory)) return;   // cannot tell, and checkThere stops it
        Path level = world.resolve("level.dat");   // the game writes this each time it saves
        for (Path backup : backups) {
            Path saved = backup.resolve(server.relativize(level));
            if (Files.exists(level) ? Files.exists(saved) && Files.mismatch(level, saved) < 0 : !Files.exists(saved)) return;
        }
        throw new IOException("someone used the world after this stopped halfway");
    }

    /** The disk of the backups can be gone for a moment. Then the server must not start with half of the work done. */
    static void checkThere(Path backup) throws IOException {
        if (!Files.isDirectory(backup)) throw new IOException("the backup is not there. Is its disk connected? " + backup);
    }

    /** After a restart, the old server can need a moment to close. */
    static void waitUntilUnused(Path world, Consumer<String> log) throws IOException {
        for (int i = 0; ; i++) {
            try {
                checkUnused(world);
                return;
            } catch (IOException e) {
                if (i >= WAIT_SECONDS) throw e;
                if (i == 0) log.accept("The world is still in use, maybe by the server that is closing. "
                    + "Waiting for at most " + WAIT_SECONDS + " seconds...");
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }
    }

    static void checkUnused(Path world) throws IOException {
        Path lock = world.resolve("session.lock");
        if (!Files.exists(lock)) return;
        try (FileChannel c = FileChannel.open(lock, StandardOpenOption.WRITE); FileLock l = c.tryLock()) {
            if (l != null) return;
        } catch (OverlappingFileLockException | FileSystemException e) {
            throw new IOException("the world is in use", e);
        }
        throw new IOException("the world is in use by another server");
    }
}
