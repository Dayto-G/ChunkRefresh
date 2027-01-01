package local.chunkrefresh;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Predicate;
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
        Undo undo;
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
                checkSpace(server, undo.backup, undo.backups);
                undo = undo.withSavedPresent(Backups.make(server, undo.backups, "-before-undo",
                    Backups.unfinishedNote(dataFolder), Set.of(file.toAbsolutePath()), log));
                undo.save(file);
            }
        } catch (IOException | RuntimeException e) {
            log.accept("UNDO CANCELLED, nothing was changed: " + e);
            Notices.keep(dataFolder, "The undo did NOT happen. Nothing was changed.\nReason: " + Notices.reason(e)
                + "\nSolve that, then run /chunkrefresh undo again.");
            try {
                Files.move(file, file.resolveSibling("cancelled-undo.properties"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e2) {
                log.accept("Delete " + file + " by hand, or the undo is tried again at the next start.");
            }
            return Result.SKIPPED_UNCHANGED;
        }
        try {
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
            log.accept("The next start goes on with it. How the server was just before the undo is saved in " + undo.savedPresent);
            return Result.FAILED_PARTWAY;
        }
    }

    /** Fails if there is no room for the undo, which first saves the present state. */
    static void checkSpace(Path server, Path backup, Path backups) throws IOException {
        long present = Backups.folderSize(server, backups), growth = growth(server, backup);
        boolean oneDisk = Files.getFileStore(server).equals(Files.getFileStore(backups));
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
        List<Path> start = bringsPaper || startJar == null ? List.of()
            : List.of(startJar, server.resolve(server.toRealPath().relativize(startJar.toRealPath())));   // it can be a link to the real one
        Predicate<Path> leave = f -> f.startsWith(data) || f.equals(own) || start.contains(f) || f.startsWith(server.resolve("logs")) || f.startsWith(backups) || f.startsWith(backup);

        List<Callable<Void>> copies = new ArrayList<>();
        Backups.walk(backup, null, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                Files.createDirectories(server.resolve(backup.relativize(d)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                Path to = server.resolve(backup.relativize(f));
                if (!leave.test(to) && !isThisPlugin(f)) copies.add(() -> { replace(f, to, server); return null; });
                return FileVisitResult.CONTINUE;
            }
        });
        Chunks.runAll(copies, Backups.COPY_THREADS, p -> { });

        Backups.walk(server, backups, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) {
                return !d.equals(server) && leave.test(d) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                if (!Files.isRegularFile(f)) return FileVisitResult.CONTINUE;   // such as a pipe to the console. Backups leave those out
                if (!leave.test(f) && (!Files.exists(backup.resolve(server.relativize(f))) || isThisPlugin(f))) Files.delete(f);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Never leaves a missing or half a file, not even when the power goes out. A link to a file elsewhere stays. A link within
     * the server makes place for the file itself, because what it points to now can go, such as a newer Paper jar.
     */
    private static void replace(Path from, Path to, Path server) throws IOException {
        boolean linkWithin = Files.isSymbolicLink(to) && Files.exists(to) && to.toRealPath().startsWith(server.toRealPath());
        if (Files.exists(to) && !linkWithin) {
            if (Files.getLastModifiedTime(to).equals(Files.getLastModifiedTime(from)) && Files.mismatch(from, to) < 0) return;
            to = to.toRealPath();   // write through links
        }
        Path tmp = to.resolveSibling(to.getFileName() + UNFINISHED);
        Files.copy(from, tmp, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING);
        try (FileChannel c = FileChannel.open(tmp, StandardOpenOption.READ)) { c.force(true); }
        Files.move(tmp, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Whether a file is a jar of this plugin, of any version and under any name. */
    static boolean isThisPlugin(Path jar) {
        if (!jar.toString().endsWith(".jar") || !jar.getParent().endsWith("plugins")) return false;
        try (ZipFile z = new ZipFile(jar.toFile())) {
            ZipEntry e = z.getEntry("paper-plugin.yml");
            return e != null && new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8).lines().anyMatch("name: ChunkRefresh"::equals);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
