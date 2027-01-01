package local.chunkrefresh;

import io.papermc.paper.ServerBuildInfo;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Starts the plugin, and holds what the commands share. What people type goes to {@link Commands}. */
public final class ChunkRefresh extends JavaPlugin {
    private final AtomicBoolean busy = new AtomicBoolean();
    /** What people painted on the map in the game. */
    private final Painting painting = new Painting();
    private final Countdown countdown = new Countdown(this);
    private MapWall walls;
    private Notices notices;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            painting.load(Painting.file(getDataPath()));
        } catch (IOException e) {
            getLogger().warning("What was painted on the map is lost: " + Notices.reason(e));
        }
        PreviewCommand previews = new PreviewCommand(this);
        BackupsCommand backups = new BackupsCommand(this);
        ConfirmCommand confirm = new ConfirmCommand(this, previews, backups);
        walls = new MapWall(this, new MapWall.Host() {
            @Override public MapScreen.Scan scan() { return previews.last() == null ? null : previews.last().scan(); }

            @Override public String problem() {
                if (isPlanned()) return "Already planned, so painting changes nothing now. To change it: /chunkrefresh cancel";
                return previews.last() != null && previews.last().canConfirm() ? null
                    : "This preview is no longer valid. Run /chunkrefresh preview again to paint or choose";
            }

            @Override public Painting painting() { return painting; }

            @Override public Terrain read(int[] area, int blocksPerPixel) throws IOException {
                Terrain terrain = new Terrain(blocksPerPixel, ChunkRefresh::mapColor);
                Chunks.draw(previews.last().dim(), area, terrain, threads());
                return terrain;
            }

            @Override public void choose(Player player, Level level) { confirm.askOnMap(player, level); }
        });
        notices = new Notices(this, getDataPath(), getServer().getMinecraftVersion());
        getServer().getPluginManager().registerEvents(notices, this);
        getServer().getPluginManager().registerEvents(backups, this);
        registerCommand("chunkrefresh", "Update Paper and regenerate far-away chunks.",
            new Commands(this, previews, confirm, new KeepCommand(this, previews), new UndoCommand(this), backups));
        Stream.concat(notices.result().stream(), notices.waiting(false).stream()).forEach(getComponentLogger()::warn);
    }

    @Override public void onDisable() { if (walls != null) walls.closeAll(); }

    Painting painting() { return painting; }

    MapWall walls() { return walls; }

    void refreshMaps() { getServer().getScheduler().runTask(this, walls::refresh); }

    Notices notices() { return notices; }

    Countdown countdown() { return countdown; }

    World overworld() { return getServer().getWorlds().getFirst(); }

    Path overworldFolder() { return getServer().getWorldContainer().toPath().resolve(overworld().getName()).toAbsolutePath().normalize(); }

    static Path serverFolder() { return Path.of("").toAbsolutePath(); }

    Path backupFolder() { return serverFolder().resolve(getConfig().getString("backup-folder", "update-backups")).normalize(); }

    /** Where the next backup goes. Fails if it cannot go there. */
    Path usableBackupFolder() throws IOException {
        Path backups = backupFolder();
        if (serverFolder().startsWith(backups)) throw new IOException("backup-folder cannot contain the server folder");
        Files.createDirectories(backups);
        if (!Files.isWritable(backups)) throw new IOException("cannot write to " + backups);
        return backups;
    }

    /** How many backups stay when old ones are deleted. 0 keeps them all, and so does anything that is not a whole number. */
    int keepBackups() { return getConfig().get("keep-backups") instanceof Integer n && n > 0 ? n : 0; }

    File keepFile() { return getDataPath().resolve("keep.yml").toFile(); }

    /** Half of the cores at most, to leave some for the players. */
    static int threads() { return Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4); }

    /** The color of a block on the game's own maps, or 0 if those look through it. */
    static int mapColor(String block) {
        try {
            return Bukkit.createBlockData(block).getMapColor().asRGB();
        } catch (IllegalArgumentException e) {
            return 0;   // not a block of this version
        }
    }

    /** The jar this server was started with. Paperclip runs Paper inside the same Java process. */
    static String runningJar(Path server) throws IOException {
        Path jar = server.resolve(System.getProperty("java.class.path", "")).normalize();
        if (!jar.toString().endsWith(".jar") || !Files.isRegularFile(jar) || !jar.startsWith(server))
            throw new IOException("cannot tell which jar starts this server. Set update-paper to false and replace the jar yourself.");
        return server.relativize(jar).toString();
    }

    /** The build number of the Paper that runs now, or 0 if it has none. */
    static int runningBuild() { return ServerBuildInfo.buildInfo().buildNumber().orElse(0); }

    interface Job { void run() throws IOException, InterruptedException; }

    /** Runs slow work, one command at a time. */
    void background(CommandSender to, Job job) {
        if (!busy.compareAndSet(false, true)) { to.sendMessage("Still working on the previous command."); return; }
        getServer().getAsyncScheduler().runNow(this, task -> {
            try {
                job.run();
            } catch (IOException | RuntimeException e) {
                to.sendMessage("Stopped: " + Notices.reason(e));
                getLogger().log(java.util.logging.Level.WARNING, "Command failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                busy.set(false);
            }
        });
    }

    int countdownSeconds() { return Math.clamp(getConfig().getInt("restart-countdown-seconds", 30), 5, 600); }

    /** Says so if an update or undo waits already. */
    boolean alreadyPlanned(CommandSender to) {
        List<Component> waiting = notices.waiting(to instanceof Player);
        waiting.forEach(to::sendMessage);
        return !waiting.isEmpty();
    }

    /** Restarts the server for what was just planned, or tells how to go on. */
    void planned(CommandSender to, String what, boolean restart) {
        refreshMaps();
        if (!restart) { alreadyPlanned(to); return; }
        to.sendMessage(Component.text(what, NamedTextColor.GOLD));
        to.sendMessage(Component.text("The server now restarts and does the rest by itself. You do not have to do anything. "
            + "When you are back, you see here how it went."));
        to.sendMessage(Component.text("Changed your mind? ", NamedTextColor.GRAY).append(Notices.cancel(to instanceof Player)));
        getServer().getScheduler().runTask(this, () -> { if (isPlanned()) countdown.start(countdownSeconds()); });   // or it was just called off
    }

    /** What is planned, and how the last update or undo went. */
    void status(CommandSender to) {
        to.sendMessage(PreviewReport.heading("ChunkRefresh"));
        to.sendMessage("This server runs Minecraft " + getServer().getMinecraftVersion() + ".");
        if (!alreadyPlanned(to)) to.sendMessage("Nothing is planned for the next restart.");
        notices.result().forEach(to::sendMessage);
    }

    private boolean isPlanned() { return Files.exists(Plan.file(getDataPath())) || Files.exists(Undo.file(getDataPath())); }

    /** Calls off what waits for the next restart. Does not wait for other work, because the restart does not either. */
    void cancel(CommandSender to) {
        try {
            boolean update = Files.deleteIfExists(Plan.file(getDataPath())), undo = Files.deleteIfExists(Undo.file(getDataPath()));
            countdown.stop();
            refreshMaps();
            to.sendMessage(undo ? "The waiting undo is cancelled." : update ? "The waiting update is cancelled."
                : busy.get() ? "Nothing is waiting yet, but the previous command is still working. Try again when it is done." : "Nothing was waiting.");
        } catch (IOException e) {
            to.sendMessage("Not cancelled: " + Notices.reason(e));
        }
    }
}
