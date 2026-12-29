package local.chunkrefresh;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Carries out a confirmed plan. Runs at server start, before any world is loaded. */
final class PendingUpdate {
    enum Result { NOTHING_PENDING, SKIPPED_UNCHANGED, DONE_TRIM_ONLY, DONE_NEW_JAR, FAILED_PARTWAY }

    /** Most disks finish sooner with a few files at a time. */
    static final int COPY_THREADS = 4;
    private static final int WAIT_SECONDS = 60;
    private static final Pattern UNFINISHED = Pattern.compile("\\d{8}-\\d{6}(-before-undo)?(-\\d+)?-incomplete");

    private PendingUpdate() {}

    static Path unfinishedBackup(Path dataFolder) { return dataFolder.resolve("unfinished-backup.txt"); }

    static Result run(Path server, Path dataFolder, Consumer<String> log) {
        Path file = Plan.file(dataFolder);
        if (!Files.exists(file)) return Result.NOTHING_PENDING;
        Plan plan = null;
        try {
            plan = Plan.load(file);
            waitUntilUnused(plan.world(), log);
            if (!plan.jar().isEmpty() && !sha256(dataFolder.resolve(plan.newJar())).equalsIgnoreCase(plan.sha256()))
                throw new IOException("the downloaded Paper jar is damaged");
            Chunks.findOverworld(plan.world());
            if (plan.finishedBackup().isEmpty()) {
                plan = plan.withBackup(backUp(server, plan.backups(), "", unfinishedBackup(dataFolder), Set.of(file.toAbsolutePath()), log));
                plan.save(file);
            }
        } catch (IOException | RuntimeException e) {
            log.accept(plan == null || plan.finishedBackup().isEmpty() ? "UPDATE CANCELLED, nothing was changed: " + e
                : "UPDATE STOPPED: " + e + ". An earlier start may already have removed chunks. Backup of the server before the update: " + plan.finishedBackup());
            Notices.keep(dataFolder, "The update did NOT happen.\nReason: " + Notices.reason(e) + "\nSolve that, then run /chunkrefresh preview and choose again.");
            try {
                Files.move(file, file.resolveSibling("cancelled.properties"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e2) {
                log.accept("Delete " + file + " by hand, or the update is tried again at the next start.");
            }
            return Result.SKIPPED_UNCHANGED;
        }
        try {
            Chunks.Dimension dim = Chunks.findOverworld(plan.world());
            log.accept("Finding chunks to remove...");
            Selection.Found kept = Chunks.findProtected(dim, plan.world(), plan.centers(), plan.radius(), List.of(plan.rules()),
                Math.clamp(Runtime.getRuntime().availableProcessors(), 1, 8), null, ScanProgress.lines(log, 5000), log).getFirst();   // nobody is playing yet
            long[] n = Chunks.trim(dim, new Selection(plan.centers(), plan.radius(), kept, plan.painted()), true, (x, z, kind) -> { });
            log.accept("Removed " + n[0] + " chunks, kept " + n[1] + ".");
            if (!plan.jar().isEmpty()) {
                Path jar = server.resolve(plan.jar());
                Path tmp = jar.resolveSibling(jar.getFileName() + ".new");
                Files.copy(dataFolder.resolve(plan.newJar()), tmp, StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp, jar, StandardCopyOption.REPLACE_EXISTING);
                log.accept("Installed " + plan.label() + " as " + plan.jar() + ".");
            }
            Files.move(file, Undo.finishedUpdate(dataFolder), StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(Painting.file(dataFolder));   // it was about the land of before
            if (!plan.newJar().isEmpty()) Files.deleteIfExists(dataFolder.resolve(plan.newJar()));
            log.accept("Backup of the server before the update: " + plan.finishedBackup());
            Notices.keep(dataFolder, "The update worked!" + (plan.jar().isEmpty() ? "" : " This is now " + plan.label() + ".") + "\n" + n[0] + " chunks become new land when someone goes there, " + n[1] + " stayed.\nNot happy with it? /chunkrefresh undo");
            return plan.jar().isEmpty() ? Result.DONE_TRIM_ONLY : Result.DONE_NEW_JAR;
        } catch (IOException | RuntimeException e) {
            log.accept("UPDATE FAILED PARTWAY: " + e);
            log.accept("The next start tries again. To give up, delete " + file + " and put the backup back by hand: " + plan.finishedBackup());
            return Result.FAILED_PARTWAY;
        }
    }

    /** After a restart, the old server can need a moment to close. */
    static void waitUntilUnused(Path world, Consumer<String> log) throws IOException {
        for (int i = 0; ; i++) {
            try {
                checkUnused(world);
                return;
            } catch (IOException e) {
                if (i >= WAIT_SECONDS) throw e;
                if (i == 0) log.accept("The world is still in use, maybe by the server that is closing. Waiting for at most " + WAIT_SECONDS + " seconds...");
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

    /**
     * Copies the server folder. The copy only gets its final name once it is complete.
     *
     * @param note     where to write down which backup is being made, to clean up if it is interrupted
     * @param leaveOut files that must not be in it, such as a plan that would run again after someone puts the backup back
     */
    static Path backUp(Path server, Path backups, String suffix, Path note, Set<Path> leaveOut, Consumer<String> log) throws IOException {
        Files.createDirectories(backups);
        deleteUnfinished(backups, note);
        long size = checkSpace(server, backups);
        String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + suffix, name = time;
        for (int i = 2; ; i++) {   // another server can make a backup in the same second
            try {
                Files.createDirectory(backups.resolve(name + "-incomplete"));
                if (!Files.exists(backups.resolve(name))) break;
                Files.delete(backups.resolve(name + "-incomplete"));
            } catch (FileAlreadyExistsException e) {
                // Try the next name.
            }
            name = time + "-" + i;
        }
        Path partial = backups.resolve(name + "-incomplete");
        Files.createDirectories(note.getParent());
        Files.writeString(note, partial.getFileName().toString());
        log.accept("Backing up " + gigabytes(size) + ". Do not stop the server...");
        List<Path> files = new ArrayList<>();
        walk(server, backups, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                Files.createDirectories(partial.resolve(server.relativize(d)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                if (Files.isRegularFile(f) && !f.toAbsolutePath().equals(note.toAbsolutePath()) && !leaveOut.contains(f.toAbsolutePath())) files.add(f);
                return FileVisitResult.CONTINUE;
            }
        });
        try {
            Chunks.runAll(files.stream().<Callable<Path>>map(f -> () ->
                Files.copy(f, partial.resolve(server.relativize(f)), StandardCopyOption.COPY_ATTRIBUTES)).toList(), COPY_THREADS, p -> { });
        } catch (IOException e) {
            deleteUnfinished(backups, note);
            throw e;
        }
        Path done = backups.resolve(name);
        Files.move(partial, done);
        Files.deleteIfExists(note);
        log.accept("Backup finished: " + done);
        return done;
    }

    /**
     * Removes what is left of a backup of this server that was interrupted. It is as large as the server and of no use.
     * Other servers can use the same folder, so this only touches the one that is written down in the note.
     */
    private static void deleteUnfinished(Path backups, Path note) {
        try {
            if (!Files.exists(note)) return;
            Path folder = backups.resolve(Files.readString(note).strip());
            if (backups.equals(folder.getParent()) && UNFINISHED.matcher(folder.getFileName().toString()).matches() && Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
                Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException { Files.delete(f); return FileVisitResult.CONTINUE; }
                    @Override public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                        if (e != null) throw e;
                        Files.delete(d);
                        return FileVisitResult.CONTINUE;
                    }
                });
            Files.delete(note);
        } catch (IOException | RuntimeException e) {
            // What cannot be deleted stays. The next backup tries again.
        }
    }

    /** Gives the size of a backup, or fails if there is no room for it. */
    static long checkSpace(Path server, Path backups) throws IOException {
        long size = folderSize(server, backups), free = Files.getFileStore(backups).getUsableSpace();
        if (free < size * 1.1) throw new IOException("not enough free disk space. The backup needs " + gigabytes((long) (size * 1.1)) + " and there is " + gigabytes(free));
        return size;
    }

    static long folderSize(Path server, Path skip) throws IOException {
        long[] n = {0};
        walk(server, skip, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) { n[0] += a.size(); return FileVisitResult.CONTINUE; }
            // Files come and go while the server is running; this is also used for the preview.
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) { return FileVisitResult.CONTINUE; }
        });
        return n[0];
    }

    static String gigabytes(long bytes) { return String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9); }

    static void walk(Path root, Path skip, SimpleFileVisitor<Path> v) throws IOException {
        Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                return d.equals(skip) ? FileVisitResult.SKIP_SUBTREE : v.preVisitDirectory(d, a);
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException { return v.visitFile(f, a); }
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException { return v.visitFileFailed(f, e); }
        });
    }

    static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
            return HexFormat.of().formatHex(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
