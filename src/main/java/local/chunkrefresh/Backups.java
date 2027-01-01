package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Makes, lists and deletes copies of the whole server folder. */
final class Backups {
    /** Most disks finish sooner with a few files at a time. */
    static final int COPY_THREADS = 4;
    /** What to do if the disk is too full. */
    static final String MAKE_ROOM = ". To delete old backups: /chunkrefresh backups";
    private static final Pattern UNFINISHED = Pattern.compile("\\d{8}-\\d{6}(-before-undo)?(-\\d+)?-incomplete");
    private static final Pattern NAME = Pattern.compile("(\\d{8}-\\d{6})(-before-undo)?(-\\d+)?");
    private static final String UNLOCKED = ".unlocked";

    /**
     * @param beforeUndo whether an undo made it, instead of an update
     * @param locked     whether only a person may decide to delete it
     */
    record Backup(Path folder, String version, boolean beforeUndo, boolean locked) {
        String name() { return folder.getFileName().toString(); }

        /** Such as "29 Dec 2026, 14:44, Minecraft 26.3, before an update". */
        String describe() { return when() + ", Minecraft " + version + ", " + (beforeUndo ? "before an undo" : "before an update"); }

        String when() {
            LocalDateTime t = time();
            return t == null ? name() : t.format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH));
        }

        /** Such as " (3 hours ago)", or empty if that is not known. */
        String ago() {
            LocalDateTime t = time();
            long minutes = t == null ? -1 : Duration.between(t, LocalDateTime.now()).toMinutes();
            if (minutes < 0) return "";
            long n = minutes < 120 ? minutes : minutes < 48 * 60 ? minutes / 60 : minutes / 60 / 24;
            return " (" + n + (minutes < 120 ? " minute" : minutes < 48 * 60 ? " hour" : " day") + (n == 1 ? "" : "s") + " ago)";
        }

        private LocalDateTime time() {
            Matcher m = NAME.matcher(name());
            try {
                return m.matches() ? LocalDateTime.parse(m.group(1), DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) : null;
            } catch (DateTimeException e) {
                return null;   // not a date after all
            }
        }
    }

    private Backups() {}

    /** Where the name of a backup is written down while it is being made. */
    static Path unfinishedNote(Path dataFolder) { return dataFolder.resolve("unfinished-backup.txt"); }

    /**
     * Written down after an update, until the server runs and its old backups can go. Until then it is not sure that the
     * update worked.
     */
    static Path cleanUpNote(Path dataFolder) { return dataFolder.resolve("clean-up-backups.txt"); }

    /**
     * A file next to a backup that holds the folder of its server. Without it the backup is locked. That way a backup stays if
     * it is from before this file existed, if it belongs to another server, or if anything goes wrong.
     */
    private static Path unlockedNote(Path backup) { return backup.resolveSibling(backup.getFileName() + UNLOCKED); }

    private static boolean isLocked(Path backup, Path server) {
        try {
            return !Files.readString(unlockedNote(backup)).strip().equals(server.toString());
        } catch (IOException e) {
            return true;
        }
    }

    static void lock(Path backup) throws IOException { Files.deleteIfExists(unlockedNote(backup)); }

    static void unlock(Path backup, Path server) throws IOException { Files.writeString(unlockedNote(backup), server.toString()); }

    /** @param world the world folder in the server folder. Backups without it, such as those of another server, are left out. Newest first */
    static List<Backup> list(Path folder, Path server, Path world) throws IOException {
        List<Backup> out = new ArrayList<>();
        if (!Files.isDirectory(folder)) return out;
        List<Path> all;
        try (Stream<Path> s = Files.list(folder)) {
            all = s.sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList();
        }
        for (Path p : all) {
            Matcher m = NAME.matcher(p.getFileName().toString());
            if (!m.matches()) continue;
            try {
                out.add(new Backup(p, Undo.versionOf(p.resolve(server.relativize(world))), m.group(2) != null, isLocked(p, server)));
            } catch (IOException | RuntimeException e) {
                // Not a whole server, so nothing to go back to.
            }
        }
        return out;
    }

    /** @param which a number in the list, from 1, or a name. Null if there is none */
    static Backup find(List<Backup> all, String which) {
        for (int i = 0; i < all.size(); i++) if (which.equals(String.valueOf(i + 1)) || which.equals(all.get(i).name())) return all.get(i);
        return null;
    }

    /**
     * The old backups that can go. Locked ones stay and do not count.
     *
     * @param all  newest first
     * @param keep how many to keep, or 0 to keep them all
     * @param last the one from before the last update, which always stays. Null if there is none
     */
    static List<Backup> tooOld(List<Backup> all, int keep, Path last) {
        if (keep == 0) return List.of();
        return all.stream().filter(b -> !b.locked()).skip(keep).filter(b -> !b.folder().equals(last)).toList();
    }

    /** The old backups that can go once one more update worked, which makes a backup of its own. */
    static List<Backup> tooOldAfterNext(List<Backup> all, int keep) {
        return keep == 1 ? all.stream().filter(b -> !b.locked()).toList() : tooOld(all, Math.max(keep - 1, 0), null);
    }

    /**
     * Deletes a backup. It first loses its name, so nobody can go back to half a backup if this is interrupted. What is left then
     * goes when the next backup is made.
     */
    static void delete(Path backup, Path note) throws IOException {
        Path folder = backup.getParent(), partial = backup.resolveSibling(backup.getFileName() + "-incomplete");
        if (!Files.isDirectory(backup, LinkOption.NOFOLLOW_LINKS)) throw new IOException("not a normal folder, so delete it by hand: " + backup);
        deleteUnfinished(folder, note);
        if (Files.exists(note)) throw new IOException("cannot delete what is left of an earlier backup: " + Files.readString(note));
        Files.createDirectories(note.getParent());
        Files.writeString(note, partial.getFileName().toString());
        Files.move(backup, partial);
        Files.deleteIfExists(unlockedNote(backup));
        deleteUnfinished(folder, note);
        if (Files.exists(note)) throw new IOException("could not delete everything in " + partial);
    }

    /**
     * Copies the server folder. The copy only gets its final name once it is complete.
     *
     * @param note     where to write down which backup is being made, to clean up if it is interrupted
     * @param leaveOut files that must not be in it, such as a plan that would run again after someone puts the backup back
     */
    static Path make(Path server, Path backups, String suffix, Path note, Set<Path> leaveOut, Consumer<String> log) throws IOException {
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
                if (Files.isRegularFile(f) && !f.toAbsolutePath().equals(note.toAbsolutePath())
                    && !leaveOut.contains(f.toAbsolutePath())) files.add(f);
                return FileVisitResult.CONTINUE;
            }
        });
        try {
            Chunks.runAll(files.stream().<Callable<Void>>map(f -> () -> {
                SafeFiles.copy(f, partial.resolve(server.relativize(f)));
                return null;
            }).toList(), COPY_THREADS, p -> { });
        } catch (IOException e) {
            deleteUnfinished(backups, note);
            throw e;
        }
        Path done = backups.resolve(name);
        Files.move(partial, done);
        Files.deleteIfExists(note);
        try {
            unlock(done, server);
        } catch (IOException e) {
            log.accept("This backup stays until you delete it, because it could not be unlocked: " + e);
        }
        log.accept("Backup finished: " + done);
        return done;
    }

    /**
     * Removes what is left of a backup of this server after making or deleting it was interrupted. It is as large as the server and of no use.
     * Other servers can use the same folder, so this only touches the one that is written down in the note.
     */
    static void deleteUnfinished(Path backups, Path note) {
        try {
            if (!Files.exists(note)) return;
            Path folder = backups.resolve(Files.readString(note).strip());
            if (backups.equals(folder.getParent()) && UNFINISHED.matcher(folder.getFileName().toString()).matches()
                && Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
                Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                        Files.delete(f);
                        return FileVisitResult.CONTINUE;
                    }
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
        long size = folderSize(server, backups);
        needRoom(backups, size, "The backup");
        return size;
    }

    /** Fails if the disk of this folder has no room for so many bytes and a little more. */
    static void needRoom(Path folder, long bytes, String what) throws IOException {
        long need = (long) (bytes * 1.1), free = Files.getFileStore(folder).getUsableSpace();
        if (free < need)
            throw new IOException("not enough free disk space. " + what + " needs " + gigabytes(need) + " and there is " + gigabytes(free) + MAKE_ROOM);
    }

    static long folderSize(Path server, Path skip) throws IOException {
        long[] n = {0};
        walk(server, skip, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) { n[0] += a.size(); return FileVisitResult.CONTINUE; }
            // Files come and go while the server is running; this is also used for the preview.
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
                if (e instanceof AccessDeniedException) throw new IOException("the server is not allowed to read " + f + ", so a backup would fail", e);
                return FileVisitResult.CONTINUE;
            }
        });
        return n[0];
    }

    static String gigabytes(long bytes) { return String.format(Locale.ROOT, "%.1f GB", bytes / 1e9); }

    /** Whether this is a backup that this plugin made. Only the backup itself: what is next to it can be the server. */
    private static boolean isBackup(Path folder) {
        String name = folder.getFileName().toString();
        return (NAME.matcher(name).matches() || UNFINISHED.matcher(name).matches()) && Files.isDirectory(folder.resolve("plugins/ChunkRefresh"));
    }

    private static boolean isUnlockedNote(Path file) {
        String name = file.getFileName().toString();
        return name.endsWith(UNLOCKED) && NAME.matcher(name.substring(0, name.length() - UNLOCKED.length())).matches();
    }

    /**
     * Visits all files, also behind links.
     *
     * @param skip the folder with backups, which is left out, also if links lead to it. Backups elsewhere, such as from before
     *             someone changed backup-folder, are then left out too. Null to visit everything
     */
    static void walk(Path root, Path skip, SimpleFileVisitor<Path> v) throws IOException {
        boolean skips = skip != null && Files.exists(skip);
        Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                // The server itself can run in a folder that was a backup.
                return skips && (Files.isSameFile(d, skip) || !d.equals(root) && isBackup(d)) ? FileVisitResult.SKIP_SUBTREE : v.preVisitDirectory(d, a);
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                return skips && isUnlockedNote(f) ? FileVisitResult.CONTINUE : v.visitFile(f, a);
            }
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException { return v.visitFileFailed(f, e); }
        });
    }
}
