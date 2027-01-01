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
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;

/** Shows how much room the backups take, deletes and locks them, and deletes old ones after an update. */
final class BackupsCommand implements Listener {
    private static final String COMMAND = "/chunkrefresh backups";

    private final ChunkRefresh plugin;

    BackupsCommand(ChunkRefresh plugin) { this.plugin = plugin; }

    void list(CommandSender to) {
        Path world = plugin.overworldFolder();
        plugin.reloadConfig();   // someone may just have changed keep-backups
        plugin.background(to, () -> {
            KnownBackups known = KnownBackups.of(plugin, world);
            if (known.all().isEmpty()) { to.sendMessage("There are no backups in " + known.folder()); return; }
            boolean player = to instanceof Player;
            to.sendMessage(PreviewReport.heading("Backups"));
            long total = 0;
            for (int i = 0; i < known.all().size(); i++) {
                Backups.Backup b = known.all().get(i);
                long size = Backups.folderSize(b.folder(), null);
                total += size;
                Component line = Component.text((i + 1) + ". " + b.describe() + ", " + Backups.gigabytes(size));
                if (b.locked()) line = line.append(Component.text(" (locked)", NamedTextColor.GOLD));
                to.sendMessage(player ? line.append(buttons(b)) : line);
            }
            to.sendMessage(Component.text("Together " + Backups.gigabytes(total) + ". Free on the disk: "
                + Backups.gigabytes(Files.getFileStore(known.folder()).getUsableSpace()) + ".", NamedTextColor.GRAY));
            to.sendMessage(Component.text(whatIsDeleted(), NamedTextColor.GRAY));
            if (!player) to.sendMessage("For number 1: " + COMMAND + " delete 1, or lock 1, or unlock 1");
        });
    }

    private String whatIsDeleted() {
        int keep = plugin.keepBackups();
        return keep == 0 ? "Old backups are never deleted by themselves (keep-backups in config.yml)."
            : "After an update that worked, only the newest " + (keep == 1 ? "one stays" : keep + " stay") + ". Locked ones always stay, and do not count.";
    }

    private static Component buttons(Backups.Backup b) {
        if (b.locked())
            return Component.text(" ").append(button("unlock", b, "It can then be deleted, by you or after an update", NamedTextColor.GRAY));
        return Component.text(" ").append(button("lock", b, "Never delete this one", NamedTextColor.AQUA))
            .append(Component.text(" ")).append(button("delete", b, "Asks you to confirm first", NamedTextColor.RED));
    }

    private static Component button(String action, Backups.Backup b, String help, TextColor color) {
        return PreviewReport.runButton(action, COMMAND + " " + action + " " + b.name(), help, color);
    }

    private interface Work { void on(Backups.Backup backup, KnownBackups known) throws IOException; }

    private void with(CommandSender to, String which, Work work) {
        Path world = plugin.overworldFolder();
        plugin.background(to, () -> {
            KnownBackups known = KnownBackups.of(plugin, world);
            Backups.Backup backup = known.find(which);
            if (backup == null) to.sendMessage("There is no backup " + which + ". To see them all: " + COMMAND);
            else work.on(backup, known);
        });
    }

    void lock(CommandSender to, String which) {
        with(to, which, (backup, known) -> {
            Backups.lock(backup.folder());
            to.sendMessage("Locked. This backup stays until you unlock it: " + backup.describe());
        });
    }

    void unlock(CommandSender to, String which) {
        with(to, which, (backup, known) -> {
            Backups.unlock(backup.folder(), ChunkRefresh.serverFolder());
            to.sendMessage("Unlocked. You can now delete this backup, and it can be deleted after an update: " + backup.describe());
        });
    }

    /** @param sure whether someone agreed. That only counts with a name, because the numbers change when a backup goes */
    void delete(CommandSender to, String which, boolean sure) {
        with(to, which, (backup, known) -> {
            if (backup.locked()) {
                to.sendMessage("Not deleted, because it is locked: " + backup.describe());
                to.sendMessage("Backups made before version 1.9.0 start locked. To unlock it: " + COMMAND + " unlock " + backup.name());
            } else if (Files.exists(Undo.file(plugin.getDataPath()))) {
                to.sendMessage("Not deleted, because an undo is planned and may need it. To call that off: /chunkrefresh cancel");
            } else if (!sure || !which.equals(backup.name())) {
                ask(to, backup, known);
            } else {
                String size = Backups.gigabytes(Backups.folderSize(backup.folder(), null));
                to.sendMessage("Deleting " + size + "...");
                Backups.delete(backup.folder(), Backups.unfinishedNote(plugin.getDataPath()));
                to.sendMessage("Deleted: " + backup.describe() + " (" + size + ")");
            }
        });
    }

    private static void ask(CommandSender to, Backups.Backup backup, KnownBackups known) throws IOException {
        to.sendMessage(PreviewReport.heading("Delete this backup?"));
        to.sendMessage(backup.describe() + ", " + Backups.gigabytes(Backups.folderSize(backup.folder(), null)));
        if (backup.folder().equals(known.last()))
            to.sendMessage(Component.text("This is the one from before your last update. Without it you cannot undo that.", NamedTextColor.RED));
        if (known.all().stream().filter(b -> b.version().equals(backup.version())).count() == 1)
            to.sendMessage(Component.text("It is your only backup of Minecraft " + backup.version() + ".", NamedTextColor.RED));
        String command = COMMAND + " delete " + backup.name() + " confirm";
        to.sendMessage(to instanceof Player
            ? PreviewReport.runButton("Yes, delete it for good", command, "You cannot get it back", NamedTextColor.RED)
            : Component.text("If you are sure: " + command));
        to.sendMessage(Component.text("Nothing is deleted yet.", NamedTextColor.GRAY));
    }

    /** Says which backups go once the update that is being planned has worked, while they can still be locked. */
    void announceCleanUp(CommandSender to, Plan plan) throws IOException {
        List<Backups.Backup> there = Backups.list(plan.backups(), ChunkRefresh.serverFolder(), plan.world());
        List<Backups.Backup> old = Backups.tooOldAfterNext(there, plugin.keepBackups());
        if (old.isEmpty()) return;
        to.sendMessage(Component.text("Once the update has worked, this is deleted to save room:", NamedTextColor.YELLOW));
        for (Backups.Backup b : old)
            to.sendMessage(Component.text("- " + b.describe() + " ").append(to instanceof Player
                ? PreviewReport.runButton("keep it", COMMAND + " lock " + b.name(), "Locks this backup, so it always stays", NamedTextColor.AQUA)
                : Component.text("  To keep it: " + COMMAND + " lock " + b.name())));
    }

    /** The first time that the server runs after an update. Only now is it sure that the update worked. */
    @EventHandler
    public void onServerLoad(ServerLoadEvent e) {
        Path note = Backups.cleanUpNote(plugin.getDataPath()), world = plugin.overworldFolder();
        if (!Files.exists(note)) return;
        plugin.background(plugin.getServer().getConsoleSender(), () -> {
            Files.delete(note);
            KnownBackups known = KnownBackups.of(plugin, world);
            for (Backups.Backup b : Backups.tooOld(known.all(), plugin.keepBackups(), known.last())) {
                String size = Backups.gigabytes(Backups.folderSize(b.folder(), null));
                Backups.delete(b.folder(), Backups.unfinishedNote(plugin.getDataPath()));
                tellOperators("Deleted an old backup to save room: " + b.describe() + " (" + size + ")");
            }
            remindOfLocked(known.all().stream().filter(Backups.Backup::locked).toList());
        });
    }

    /** Locked backups never go by themselves, so without this people can forget how much room they take. */
    private void remindOfLocked(List<Backups.Backup> locked) throws IOException {
        if (locked.isEmpty()) return;
        long size = 0;
        for (Backups.Backup b : locked) size += Backups.folderSize(b.folder(), null);
        tellOperators("You still have " + locked.size() + (locked.size() == 1 ? " locked backup (" : " locked backups (")
            + Backups.gigabytes(size) + "). To see or delete them: " + COMMAND);
    }

    /** Right after a restart nobody is in the game yet, so those who join later hear it too. */
    private void tellOperators(String text) {
        plugin.notices().add(text);
        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.getServer().broadcast(Component.text(text, NamedTextColor.GRAY), "chunkrefresh.use"));
    }
}
