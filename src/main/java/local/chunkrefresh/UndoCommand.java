package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Shows the backups, explains what going back to one means, and plans it. */
final class UndoCommand {
    private final ChunkRefresh plugin;

    UndoCommand(ChunkRefresh plugin) { this.plugin = plugin; }

    /**
     * The backups of this server.
     *
     * @param folder where they are
     * @param last   the one from before the last update, even if it is gone. Null if there was no update
     */
    private record Known(Path folder, Path last, List<Backups.Backup> all) {
        /** @param which a number in the list or a name, or null for the last update */
        Backups.Backup find(String which) {
            return which != null ? Backups.find(all, which) : all.stream().filter(b -> b.folder().equals(last)).findFirst().orElse(null);
        }
    }

    /**
     * What going back to a backup involves.
     *
     * @param bringsPaper whether the backup holds the jar that starts this server
     * @param restarts    whether the server can do it all by itself
     */
    private record Way(boolean bringsPaper, boolean restarts) {}

    private Known known(Path world) throws IOException {
        Path finished = Undo.finishedUpdate(plugin.getDataPath()), folder = plugin.backupFolder(), last = null;
        if (Files.exists(finished)) {
            Plan done = Plan.load(finished);
            folder = done.backups();
            last = Path.of(done.finishedBackup());
        }
        return new Known(folder, last, Backups.list(folder, ChunkRefresh.serverFolder().relativize(world)));
    }

    private Way way(Backups.Backup to) {
        boolean bringsPaper;
        try {
            bringsPaper = Files.isRegularFile(to.folder().resolve(ChunkRefresh.runningJar(ChunkRefresh.serverFolder())));
        } catch (IOException e) {
            bringsPaper = false;   // started from somewhere else, such as by Docker
        }
        return new Way(bringsPaper, SelfStart.possible(plugin.getDataPath()) && (bringsPaper || to.version().equals(running())));
    }

    private String running() { return plugin.getServer().getMinecraftVersion(); }

    void list(CommandSender to) {
        Path world = plugin.overworldFolder();
        plugin.background(to, () -> {
            Known known = known(world);
            if (known.all.isEmpty()) { to.sendMessage("There are no backups to go back to in " + known.folder); return; }
            boolean player = to instanceof Player;
            to.sendMessage(PreviewReport.heading("Backups you can go back to"));
            int number = 1;
            for (Backups.Backup b : known.all) {
                Component line = Component.text(number++ + ". " + b.describe() + " ");
                to.sendMessage(!player ? line : line.append(PreviewReport.runButton("choose", "/chunkrefresh undo " + b.name(),
                    "First explains what happens", NamedTextColor.AQUA)));
            }
            if (!player) to.sendMessage("To go back to number 1: /chunkrefresh undo 1. That first explains what happens.");
        });
    }

    /** Says what would happen, and how to agree. */
    void explain(CommandSender to, String which) {
        Path world = plugin.overworldFolder();
        plugin.background(to, () -> {
            if (plugin.alreadyPlanned(to)) return;
            Known known = known(world);
            Backups.Backup backup = known.find(which);
            if (backup == null) { notThere(to, which, known); return; }
            String version = backup.version(), size = Backups.gigabytes(Backups.folderSize(ChunkRefresh.serverFolder(), known.folder));
            boolean sameVersion = version.equals(running());
            Way way = way(backup);
            to.sendMessage(PreviewReport.heading("Go back to an older backup?"));
            to.sendMessage(line("Back to: ", "Minecraft " + version + ", as it was on " + backup.when(), NamedTextColor.GREEN));
            to.sendMessage(line("You lose: ", "everything players did since then" + backup.ago() + ": builds, items and explored land, in all worlds",
                NamedTextColor.RED));
            to.sendMessage(line("Safe: ", "a copy of how it is now is saved first (" + size + ")", NamedTextColor.WHITE));
            if (which == null && sameVersion && known.all.stream().anyMatch(b -> !b.version().equals(running())))
                to.sendMessage(Component.text("Note: you are on " + version + " already. This only undoes your last land refresh. "
                    + "To get an older Minecraft version, choose another backup.", NamedTextColor.YELLOW));
            String restart = !way.bringsPaper && !sameVersion
                ? "This server gets Paper from Docker or a panel, so you then have to choose " + version + " there yourself."
                : way.restarts ? "The server restarts by itself and is back in a few minutes."
                : "You then have to restart the server, and start it once more when it stops.";
            to.sendMessage(Component.text(restart, NamedTextColor.GRAY));
            to.sendMessage(howToAgree("/chunkrefresh undo " + backup.name() + " confirm", way.restarts, to instanceof Player));
            to.sendMessage(Component.text("Nothing has happened yet. ", NamedTextColor.GRAY).append(others(to)));
        });
    }

    private Component howToAgree(String command, boolean restarts, boolean player) {
        if (!player)
            return Component.text("If you are sure: " + command + (restarts ? "   (restarts now; add \"later\" to wait for the next restart)" : ""));
        Component later = PreviewReport.runButton(restarts ? "Undo at the next restart" : "Yes, undo it", command + " later",
            "Nothing happens until you restart the server", NamedTextColor.GOLD);
        if (!restarts) return later;
        return PreviewReport.runButton("Undo and restart now", command,
            "Warns all players and restarts after " + plugin.countdownSeconds() + " seconds", NamedTextColor.RED)
                .append(Component.text("  ")).append(later);
    }

    /** @param later whether to wait for the next restart, instead of restarting now */
    void plan(CommandSender to, String which, boolean later) {
        Path world = plugin.overworldFolder();
        plugin.background(to, () -> {
            if (plugin.alreadyPlanned(to)) return;
            Known known = known(world);
            Backups.Backup backup = known.find(which);
            if (backup == null) { notThere(to, which, known); return; }
            try {
                Undo.checkSpace(ChunkRefresh.serverFolder(), backup.folder(), known.folder);
            } catch (IOException e) {
                to.sendMessage("Not planned: " + Notices.reason(e));
                return;
            }
            Way way = way(backup);
            new Undo(backup.folder(), world, backup.version(), way.bringsPaper, known.folder, "").save(Undo.file(plugin.getDataPath()));
            plugin.planned(to, "The undo is planned: back to Minecraft " + backup.version() + ".", way.restarts && !later);
        });
    }

    private static void notThere(CommandSender to, String which, Known known) {
        to.sendMessage(which != null ? "There is no backup " + which + "."
            : known.last == null ? "There is no last update to undo." : "The backup from before the last update is gone: " + known.last);
        if (!known.all.isEmpty()) to.sendMessage(others(to));
    }

    private static Component others(CommandSender to) {
        String command = "/chunkrefresh undo list";
        return Component.text("Other backups: ", NamedTextColor.GRAY).append(to instanceof Player
            ? PreviewReport.runButton("show the list", command, "Shows the date and Minecraft version of each", NamedTextColor.AQUA)
                : Component.text(command));
    }

    private static Component line(String label, String text, TextColor color) {
        return Component.text(label, NamedTextColor.GRAY).append(Component.text(text, color));
    }
}
