package local.chunkrefresh;

import java.io.IOException;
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

/** Makes copies of the whole server folder, and lists the finished ones to choose one to go back to. */
final class Backups {
    /** Most disks finish sooner with a few files at a time. */
    static final int COPY_THREADS = 4;
    private static final Pattern UNFINISHED = Pattern.compile("\\d{8}-\\d{6}(-before-undo)?(-\\d+)?-incomplete");
    private static final Pattern NAME = Pattern.compile("(\\d{8}-\\d{6})(-before-undo)?(-\\d+)?");

    /** @param beforeUndo whether an undo made it, instead of an update */
    record Backup(Path folder, String version, boolean beforeUndo) {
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

    /** @param world the world folder, relative to the server. Backups without it, such as those of another server, are left out. Newest first */
    static List<Backup> list(Path folder, Path world) throws IOException {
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
                out.add(new Backup(p, Undo.versionOf(p.resolve(world)), m.group(2) != null));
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
        long size = folderSize(server, backups), free = Files.getFileStore(backups).getUsableSpace();
        if (free < size * 1.1)
            throw new IOException("not enough free disk space. The backup needs " + gigabytes((long) (size * 1.1))
                + " and there is " + gigabytes(free));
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

    static String gigabytes(long bytes) { return String.format(Locale.ROOT, "%.1f GB", bytes / 1e9); }

    static void walk(Path root, Path skip, SimpleFileVisitor<Path> v) throws IOException {
        Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                return d.equals(skip) ? FileVisitResult.SKIP_SUBTREE : v.preVisitDirectory(d, a);
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException { return v.visitFile(f, a); }
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException { return v.visitFileFailed(f, e); }
        });
    }
}
