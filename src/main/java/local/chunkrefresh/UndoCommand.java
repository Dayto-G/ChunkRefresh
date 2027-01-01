package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
     * What going back to a backup involves.
     *
     * @param bringsPaper whether the undo puts the old Paper back: the backup holds the jar that starts this server, and update-paper is on
     * @param restarts    whether the server can do it all by itself
     */
    private record Way(boolean bringsPaper, boolean restarts) {}

    private Way way(Backups.Backup to) {
        boolean bringsPaper;
        try {
            bringsPaper = PaperChoice.allowed(plugin) && Files.isRegularFile(to.folder().resolve(ChunkRefresh.runningJar(ChunkRefresh.serverFolder())));
        } catch (IOException e) {
            bringsPaper = false;   // started from somewhere else, such as by Docker
        }
        return new Way(bringsPaper, SelfStart.possible(plugin.getDataPath()) && (bringsPaper || to.version().equals(running())));
    }

    private String running() { return plugin.getServer().getMinecraftVersion(); }

    void list(CommandSender to) {
        Path world = plugin.overworldFolder();
        plugin.background(to, () -> {
            KnownBackups known = KnownBackups.of(plugin, world);
            if (known.all().isEmpty()) { to.sendMessage("There are no backups to go back to in " + known.folder()); return; }
            boolean player = to instanceof Player;
            to.sendMessage(PreviewReport.heading("Backups you can go back to"));
            int number = 1;
            for (Backups.Backup b : known.all()) {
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
        plugin.reloadConfig();   // someone may just have changed backup-folder
        plugin.background(to, () -> {
            if (plugin.alreadyPlanned(to)) return;
            KnownBackups known = KnownBackups.of(plugin, world);
            Backups.Backup backup = known.find(which);
            if (backup == null) { notThere(to, which, known); return; }
            String version = backup.version(), size = Backups.gigabytes(Backups.folderSize(ChunkRefresh.serverFolder(), plugin.usableBackupFolder()));
            boolean sameVersion = version.equals(running());
            Way way = way(backup);
            to.sendMessage(PreviewReport.heading("Go back to an older backup?"));
            to.sendMessage(line("Back to: ", "Minecraft " + version + ", as it was on " + backup.when(), NamedTextColor.GREEN));
            to.sendMessage(line("You lose: ", "everything players did since then" + backup.ago() + ": builds, items and explored land, in all worlds",
                NamedTextColor.RED));
            to.sendMessage(line("Safe: ", "a copy of how it is now is saved first (" + size + ")", NamedTextColor.WHITE));
            if (which == null && sameVersion && known.all().stream().anyMatch(b -> !b.version().equals(running())))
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
        plugin.reloadConfig();
        plugin.background(to, () -> {
            if (plugin.alreadyPlanned(to)) return;
            KnownBackups known = KnownBackups.of(plugin, world);
            Backups.Backup backup = known.find(which);
            if (backup == null) { notThere(to, which, known); return; }
            Path present = plugin.usableBackupFolder();   // not where the old one is, if someone changed backup-folder since
            Backups.deleteUnfinished(present, Backups.unfinishedNote(plugin.getDataPath()));
            try {
                Undo.checkSpace(ChunkRefresh.serverFolder(), backup.folder(), present);
            } catch (IOException e) {
                to.sendMessage("Not planned: " + Notices.reason(e));
                return;
            }
            Way way = way(backup);
            new Undo(backup.folder(), world, backup.version(), way.bringsPaper, present, "").save(Undo.file(plugin.getDataPath()));
            plugin.planned(to, "The undo is planned: back to Minecraft " + backup.version() + ".", way.restarts && !later);
        });
    }

    private static void notThere(CommandSender to, String which, KnownBackups known) {
        to.sendMessage(which != null ? "There is no backup " + which + "."
            : known.last() == null ? "There is no last update to undo." : "The backup from before the last update is gone: " + known.last());
        if (!known.all().isEmpty()) to.sendMessage(others(to));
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
