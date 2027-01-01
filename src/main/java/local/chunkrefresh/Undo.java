package local.chunkrefresh;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Puts the backup from before an update back, at server start and before any world is loaded.
 *
 * <p>It can be interrupted at any moment. First the present state gets a backup of its own. Then each file is replaced
 * in one step by a finished copy, so there is always a whole Paper jar and a whole copy of this plugin to start with, and
 * the next start goes on where this one stopped. Files that are not in the backup go last.
 *
 * @param backup       the backup to put back
 * @param world        the world folder
 * @param version      the Minecraft version of the backup
 * @param bringsPaper  whether the backup holds the Paper jar this server starts with. If not, someone else has to put
 *                     the old version back, and the undo waits for that
 * @param savedPresent the finished backup of the present state, or empty
 */
record Undo(Path backup, Path world, String version, boolean bringsPaper, Path backups, String savedPresent) {
    /** After DONE the server has to start again, because it already loaded the Paper and the plugins from before the undo. */
    enum Result { NOTHING_PENDING, WAITING_FOR_OLD_PAPER, SKIPPED_UNCHANGED, DONE, FAILED_PARTWAY }

    private static final String UNFINISHED = ".chunkrefresh-new";
    /** In bytes. Other programs can write something while this looks at both disks. */
    private static final long SAME_ROOM = 10_000_000;

    static Path file(Path dataFolder) { return dataFolder.resolve("undo.properties"); }

    static Path finishedUpdate(Path dataFolder) { return dataFolder.resolve("finished.properties"); }

    private Undo withSavedPresent(Path done) { return new Undo(backup, world, version, bringsPaper, backups, done.toString()); }

    void save(Path file) throws IOException {
        Properties p = new Properties();
        p.setProperty("backup", backup.toString());
        p.setProperty("world", world.toString());
        p.setProperty("version", version);
        p.setProperty("brings-paper", Boolean.toString(bringsPaper));
        p.setProperty("backups", backups.toString());
        p.setProperty("saved-present", savedPresent);
        SafeFiles.save(file, p, "Do not delete this file once the undo has started");
    }

    static Undo load(Path file) throws IOException {
        Properties p = SafeFiles.load(file);
        for (String key : List.of("backup", "world", "version", "brings-paper", "backups", "saved-present"))
            if (p.getProperty(key) == null) throw new IOException(file.getFileName() + " has no " + key);
        return new Undo(Path.of(p.getProperty("backup")), Path.of(p.getProperty("world")), p.getProperty("version"),
            Boolean.parseBoolean(p.getProperty("brings-paper")), Path.of(p.getProperty("backups")), p.getProperty("saved-present"));
    }

    /** The Minecraft version that last saved a world. */
    static String versionOf(Path world) throws IOException {
        if (Nbt.readFile(world.resolve("level.dat")).get("Data") instanceof Map<?, ?> data && data.get("Version") instanceof Map<?, ?> v
            && v.get("Name") instanceof String name) return name;
        throw new IOException("cannot tell the Minecraft version of " + world);
    }

    /**
     * @param ownJar   the jar of this plugin, which stays: the one in the backup may not know how to go on after an interruption
     * @param startJar the jar that starts the server, or null if it is not in the server folder. It stays if the backup does not bring it
     */
    static Result run(Path server, Path dataFolder, Path ownJar, Path startJar, String runningVersion, Consumer<String> log) {
        Path file = file(dataFolder);
        if (!Files.exists(file)) return Result.NOTHING_PENDING;
        Undo undo = null;
        try {
            undo = load(file);
            if (undo.savedPresent.isEmpty()) {
                if (!undo.bringsPaper && !runningVersion.equals(undo.version)) {
                    log.accept("An undo is waiting for you to put Paper " + undo.version + " back. This is " + runningVersion
                        + ". To call it off: /chunkrefresh cancel");
                    return Result.WAITING_FOR_OLD_PAPER;
                }
                PendingUpdate.waitUntilUnused(undo.world, log);
                if (!Files.isDirectory(undo.backup.resolve(server.relativize(undo.world))))
                    throw new IOException("the backup is gone or has no world: " + undo.backup);
                Chunks.findOverworld(undo.backup.resolve(server.relativize(undo.world)));   // or all land would go
                Backups.deleteUnfinished(undo.backups, Backups.unfinishedNote(dataFolder));   // an interrupted start left it, and it takes room
                checkSpace(server, undo.backup, undo.backups);
                undo = undo.withSavedPresent(Backups.make(server, undo.backups, "-before-undo",
                    Backups.unfinishedNote(dataFolder), Set.of(file.toAbsolutePath()), log));
                undo.save(file);
            } else {
                PendingUpdate.waitUntilUnused(undo.world, log);
                PendingUpdate.checkNotPlayedSince(server, undo.world, List.of(Path.of(undo.savedPresent), undo.backup));
            }
        } catch (IOException | RuntimeException e) {
            boolean unchanged = undo == null || undo.savedPresent.isEmpty();
            String partly = unchanged ? "" : "\nAn earlier start may already have put back a part. How the server was before that is saved in "
                + undo.savedPresent;
            log.accept((unchanged ? "UNDO CANCELLED, nothing was changed: " : "UNDO STOPPED: ") + e + partly);
            Notices.keep(dataFolder, (unchanged ? "The undo did NOT happen. Nothing was changed." : "The undo did NOT finish.")
                + "\nReason: " + Notices.reason(e) + partly + "\nSolve that, then run /chunkrefresh undo again.");
            try {
                Files.move(file, file.resolveSibling("cancelled-undo.properties"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e2) {
                log.accept("Delete " + file + " by hand, or the undo is tried again at the next start.");
            }
            return Result.SKIPPED_UNCHANGED;
        }
        try {
            PendingUpdate.checkThere(undo.backup);
            PendingUpdate.checkThere(Path.of(undo.savedPresent));
            log.accept("Putting back the server from " + undo.backup + ". Do not stop the server...");
            undo.putBack(server, dataFolder, ownJar, startJar);
            Path finished = finishedUpdate(dataFolder);
            if (Files.exists(finished)) Files.move(finished, finished.resolveSibling("undone.properties"), StandardCopyOption.REPLACE_EXISTING);
            Files.delete(file);
            log.accept("The server is back to how it was before the update, with Minecraft " + undo.version + ".");
            Notices.keep(dataFolder, "The undo worked! You are back on Minecraft " + undo.version
                + ".\nHow it was just before the undo is saved too: /chunkrefresh undo list");
            log.accept("How it was just before this undo is saved in " + undo.savedPresent);
            return Result.DONE;
        } catch (IOException | RuntimeException e) {
            log.accept("UNDO FAILED PARTWAY: " + e);
            log.accept("The next start goes on with it. To give up, delete " + file + " and put the backup back by hand. How the server was just before the undo is saved in " + undo.savedPresent);
            return Result.FAILED_PARTWAY;
        }
    }

    /** Fails if there is no room for the undo, which first saves the present state. */
    static void checkSpace(Path server, Path backup, Path backups) throws IOException {
        long present = Backups.folderSize(server, backups), growth = growth(server, backup);
        // Parts of one disk, such as two Docker volumes, look like disks of their own. But they have just as much room left.
        long difference = Files.getFileStore(server).getUsableSpace() - Files.getFileStore(backups).getUsableSpace();
        boolean oneDisk = Math.abs(difference) < SAME_ROOM;
        Backups.needRoom(backups, oneDisk ? present + growth : present, "The undo first saves the present state. That");
        if (!oneDisk) Backups.needRoom(server, growth, "Putting the backup back");
    }

    /** How much larger the server can get while files are put back. Those that are not in the backup only go at the end. */
    private static long growth(Path server, Path backup) throws IOException {
        long[] n = {0};
        Backups.walk(backup, null, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                Path now = server.resolve(backup.relativize(f));
                n[0] += Math.max(0, a.size() - (Files.exists(now) ? Files.size(now) : 0));
                return FileVisitResult.CONTINUE;
            }
        });
        return n[0];
    }

    private void putBack(Path server, Path dataFolder, Path ownJar, Path startJar) throws IOException {
        // The backup may hold the confirmed plan of the update, which would start the update again.
        Path data = dataFolder.toAbsolutePath().normalize(), own = ownJar.toAbsolutePath().normalize();
        // A backup with another start jar than the one in use now must not take that away.
        List<Path> start = startJar == null || bringsPaper && Files.exists(backup.resolve(server.relativize(startJar))) ? List.of()
            : List.of(startJar, inServer(startJar, server));   // it can be a link to the real one
        Path realData = inServer(data, server), realOwn = inServer(own, server);   // the plugins folder can be a link
        Predicate<Path> leave = f -> f.startsWith(data) || f.startsWith(realData) || f.equals(own) || f.equals(realOwn) || start.contains(f) || f.startsWith(server.resolve("logs")) || f.startsWith(backups) || f.startsWith(backup);

        List<Callable<Void>> copies = new ArrayList<>();
        Set<Path> inBackup = new HashSet<>();   // remembered, because a disk that drops out halfway would look like an empty backup
        Backups.walk(backup, null, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                Path to = server.resolve(backup.relativize(d));
                if (leave.test(to)) return FileVisitResult.SKIP_SUBTREE;
                inBackup.add(to);
                if (isLinkWithin(to, server) && !data.startsWith(to)) {
                    Path real = backup.resolve(server.relativize(inServer(to, server)));
                    if (sameFiles(d, real)) return FileVisitResult.SKIP_SUBTREE;   // it was a link then too, and the real folder gets the files
                    Files.delete(to);
                } else if (Files.exists(to, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(to)) {
                    Files.delete(to);
                }
                Files.createDirectories(to);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                Path to = server.resolve(backup.relativize(f));
                if (isThisPlugin(f, backup)) return FileVisitResult.CONTINUE;
                inBackup.add(to);
                if (!leave.test(to)) copies.add(() -> { replace(f, to, server); return null; });
                return FileVisitResult.CONTINUE;
            }
        });
        Chunks.runAll(copies, Backups.COPY_THREADS, p -> { });

        Backups.walk(server, backups, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                if (d.equals(server)) return FileVisitResult.CONTINUE;
                if (leave.test(d)) return FileVisitResult.SKIP_SUBTREE;
                if (!Files.isSymbolicLink(d)) return FileVisitResult.CONTINUE;
                if (!inBackup.contains(d)) Files.delete(d);   // only the link, because the files in there are not part of this folder
                else if (!isLinkWithin(d, server)) return FileVisitResult.CONTINUE;
                return FileVisitResult.SKIP_SUBTREE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                if (!Files.isRegularFile(f)) return FileVisitResult.CONTINUE;   // such as a pipe to the console. Backups leave those out
                if (!leave.test(f) && !inBackup.contains(f)) Files.delete(f);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Never leaves a missing or half a file, not even when the power goes out. A link to a file elsewhere stays. A link within
     * the server makes place for the file itself, because what it points to now can go, such as a newer Paper jar.
     */
    private static void replace(Path from, Path to, Path server) throws IOException {
        if (Files.isDirectory(to, LinkOption.NOFOLLOW_LINKS)) deleteFolder(to);
        if (Files.isRegularFile(to) && !isLinkWithin(to, server)) {
            if (Files.getLastModifiedTime(to).equals(Files.getLastModifiedTime(from)) && Files.mismatch(from, to) < 0) return;
            to = to.toRealPath();   // write through links
        }
        Path tmp = to.resolveSibling(to.getFileName() + UNFINISHED);
        SafeFiles.copy(from, tmp);
        SafeFiles.move(tmp, to);
    }

    /** Where a file really is, as a path in the server folder. */
    private static Path inServer(Path file, Path server) throws IOException {
        return server.resolve(server.toRealPath().relativize(file.toRealPath()));
    }

    private static boolean isLinkWithin(Path link, Path server) throws IOException {
        return Files.isSymbolicLink(link) && Files.exists(link) && link.toRealPath().startsWith(server.toRealPath());
    }

    private static void deleteFolder(Path folder) throws IOException {
        List<Path> all;
        try (Stream<Path> s = Files.walk(folder)) { all = s.sorted(Comparator.reverseOrder()).toList(); }
        for (Path p : all) Files.delete(p);
    }

    /** Whether two folders of a backup are copies of one folder. Copies keep the date of each file. */
    private static boolean sameFiles(Path a, Path b) throws IOException {
        return Files.isDirectory(b) && dates(a).equals(dates(b));
    }

    private static Map<Path, FileTime> dates(Path folder) throws IOException {
        Map<Path, FileTime> out = new HashMap<>();
        List<Path> files;
        try (Stream<Path> s = Files.walk(folder)) { files = s.filter(Files::isRegularFile).toList(); }
        for (Path f : files) out.put(folder.relativize(f), Files.getLastModifiedTime(f));
        return out;
    }

    /** Whether a file is a jar of this plugin, of any version and under any name. */
    private static boolean isThisPlugin(Path jar, Path server) {
        if (!jar.toString().endsWith(".jar") || !jar.getParent().equals(server.resolve("plugins"))) return false;
        try (ZipFile z = new ZipFile(jar.toFile())) {
            ZipEntry e = z.getEntry("paper-plugin.yml");
            return e != null && new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8).lines().anyMatch("name: ChunkRefresh"::equals);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
