package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Tells operators in the game what waits for the next restart, and how the last update or undo went. Those run before the
 * game starts, so otherwise only the console would know.
 */
final class Notices implements Listener {
    private final ChunkRefresh plugin;
    private final Path dataFolder;
    private final String runningVersion;
    /** How the last update or undo went, or null. */
    private volatile String result;

    Notices(ChunkRefresh plugin, Path dataFolder, String runningVersion) {
        this.plugin = plugin;
        this.dataFolder = dataFolder;
        this.runningVersion = runningVersion;
        String text = null;
        try {
            if (Files.exists(file(dataFolder))) text = Files.readString(file(dataFolder)).strip();
        } catch (IOException e) {
            plugin.getLogger().warning("Could not read how the last update or undo went: " + e);
        }
        result = text;
    }

    private static Path file(Path dataFolder) { return dataFolder.resolve("last-result.txt"); }

    /** Keeps a result until an operator has seen it. */
    static void keep(Path dataFolder, String text) {
        try {
            Files.writeString(file(dataFolder), text);
        } catch (IOException e) {
            // The console has it too.
        }
    }

    /** Adds to how the last update went, also for operators who join later. */
    void add(String line) {
        result = result == null ? line : result + "\n" + line;
        keep(dataFolder, result);
    }

    static String reason(Exception e) { return e.getMessage() == null ? e.toString() : e.getMessage(); }

    /**
     * What waits for the next restart. Empty if nothing does.
     *
     * @param alone whether the server can start itself again halfway
     */
    static List<Component> waiting(Path dataFolder, String runningVersion, boolean alone, boolean toPlayer) {
        List<Component> out = new ArrayList<>();
        boolean undoing = Files.exists(Undo.file(dataFolder));
        if (!undoing && !Files.exists(Plan.file(dataFolder))) return out;
        String byItself = "Restart the server when it suits you. It does the rest by itself.";
        String then = alone ? byItself
            : "1. Restart the server. It does the work and then stops by itself.\n2. Start it once more. Done!";
        String title = "An update is planned.";
        if (!undoing) {
            try {
                if (Plan.load(Plan.file(dataFolder)).jar().isEmpty()) then = byItself;   // without another Paper, it never stops halfway
            } catch (IOException e) {
                title = "An update is planned, but its file cannot be read: " + reason(e);
            }
        } else {
            try {
                Undo undo = Undo.load(Undo.file(dataFolder));
                title = "An undo is planned: back to Minecraft " + undo.version() + ".";
                if (!undo.bringsPaper() && !runningVersion.equals(undo.version()))
                    then = "This server gets Paper from Docker or a panel. Choose " + undo.version() + " there, then restart.";
            } catch (IOException e) {
                title = "An undo is planned, but its file cannot be read: " + reason(e);
            }
        }
        out.add(Component.text(title, NamedTextColor.GOLD).append(Component.text(" It has not happened yet.", NamedTextColor.YELLOW)));
        for (String s : then.split("\n")) out.add(Component.text(s, NamedTextColor.WHITE));
        out.add(Component.text("Changed your mind? ", NamedTextColor.GRAY).append(cancel(toPlayer)));
        return out;
    }

    static Component cancel(boolean toPlayer) {
        return toPlayer ? PreviewReport.runButton("call it off", "/chunkrefresh cancel", "Nothing will happen then", NamedTextColor.AQUA)
            : Component.text("/chunkrefresh cancel");
    }

    List<Component> waiting(boolean toPlayer) { return waiting(dataFolder, runningVersion, SelfStart.possible(dataFolder), toPlayer); }

    /** How the last update or undo went. Empty if that is not known. */
    List<Component> result() {
        if (result == null) return List.of();
        String[] lines = result.split("\n");
        List<Component> out = new ArrayList<>();
        out.add(Component.text(lines[0], lines[0].contains(" NOT ") ? NamedTextColor.RED : NamedTextColor.GREEN));
        for (int i = 1; i < lines.length; i++) out.add(Component.text(lines[i], NamedTextColor.GRAY));
        return out;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player player = e.getPlayer();
        if (!player.hasPermission("chunkrefresh.use")) return;
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {   // after the welcome messages
            if (!player.isOnline()) return;
            List<Component> news = new ArrayList<>(result());
            if (!news.isEmpty()) {
                try {
                    Files.deleteIfExists(file(dataFolder));
                } catch (IOException x) {
                    // Then it is shown again after the next restart.
                }
            }
            news.addAll(waiting(true));
            if (news.isEmpty()) return;
            player.sendMessage(PreviewReport.heading("ChunkRefresh"));
            news.forEach(player::sendMessage);
        }, 40);
    }
}
