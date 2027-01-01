package local.chunkrefresh;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Turns the last preview into a planned update, once someone agreed to everything that needs a yes. */
final class ConfirmCommand {
    /** Accepts a Paper version that is not stable yet. */
    private static final String UNSTABLE = "unstable";
    /** Also removes builds that someone painted over. */
    private static final String PAINTED = "painted";
    /** Waits for the next restart, instead of restarting now. */
    private static final String LATER = "later";
    /** The words that people can add to confirm. */
    static final List<String> AGREED = List.of(UNSTABLE, PAINTED, LATER);

    private final ChunkRefresh plugin;
    private final PreviewCommand previews;
    private final BackupsCommand backups;

    ConfirmCommand(ChunkRefresh plugin, PreviewCommand previews, BackupsCommand backups) {
        this.plugin = plugin;
        this.previews = previews;
        this.backups = backups;
    }

    /**
     * @param wanted the level as typed, or null if none was given
     * @param agreed some of {@link #AGREED}
     */
    void confirm(CommandSender to, String wanted, Set<String> agreed) throws IOException, InterruptedException {
        if (plugin.countdown().running()) { to.sendMessage("The server is about to restart. To stop that: /chunkrefresh cancel"); return; }
        if (plugin.alreadyPlanned(to)) return;
        PreviewCommand.Last last = previews.last();
        if (last == null || !last.canConfirm()) {
            to.sendMessage("There is no preview to confirm. A preview is forgotten when the server restarts or the keep list changes. "
                + "Run /chunkrefresh preview again.");
            return;
        }
        Map<Level, Plan> plans = last.plans();
        Level level = wanted == null && plans.size() == 1 ? plans.keySet().iterator().next() : Level.of(wanted);
        if (level == null || !plans.containsKey(level)) {
            to.sendMessage((wanted == null ? "Which level?" : "The last preview has no level " + wanted + ".") + " Use: /chunkrefresh confirm "
                + plans.keySet().stream().map(Level::toString).collect(Collectors.joining(" | ")));
            return;
        }
        Map<Long, Painting.Mark> marks = plugin.painting().marks();
        List<Long> over = paintedOver(last.scan(), level, marks);
        if (!over.isEmpty() && !agreed.contains(PAINTED)) {
            to.sendMessage("Not confirmed. On the map you painted over " + places(over) + ". Everything there would be removed.");
            offer(to, "To do that: ", "remove those too", level, agreed, PAINTED);
            return;
        }
        Plan plan = plans.get(level).withPaint(marks);
        PaperChoice paper;
        try {
            paper = PaperChoice.of(plugin);
        } catch (IOException e) {
            to.sendMessage("Not confirmed: " + Notices.reason(e));
            to.sendMessage("Your preview is still there, so you can confirm again later without a new one, until the server restarts.");
            return;
        }
        try {
            Backups.checkSpace(ChunkRefresh.serverFolder(), plan.backups());
        } catch (IOException e) {
            to.sendMessage("Not confirmed: " + Notices.reason(e));
            return;
        }
        PaperBuild build = paper.build();
        if (paper.needsConsent(plugin) && !agreed.contains(UNSTABLE)) {
            to.sendMessage("Not confirmed. Paper " + build.version() + " has no stable version yet. The newest is build " + build.id()
                + " (" + build.channel() + "). It can still have bugs that crash the server or damage the world.");
            offer(to, "Best is to wait for the stable version. To use this one anyway: ", "use it anyway", level, agreed, UNSTABLE);
            return;
        }
        if (build != null) {
            to.sendMessage("Downloading " + build.label() + "...");
            plan = paper.addTo(plan, plugin);
        }
        plan.save(Plan.file(plugin.getDataPath()));
        backups.announceCleanUp(to, plan.world());
        plugin.planned(to, "The update is planned, with level " + level + ".", SelfStart.possible(plugin.getDataPath()) && !agreed.contains(LATER));
    }

    /** Shows the command that agrees to one more thing. */
    private static void offer(CommandSender to, String why, String label, Level level, Set<String> agreed, String word) {
        String words = Stream.concat(agreed.stream(), Stream.of(word)).sorted().collect(Collectors.joining(" "));
        String command = "/chunkrefresh confirm " + level + " " + words;
        to.sendMessage(Component.text(why).append(to instanceof Player
            ? PreviewReport.button(label, command, "Puts the command in your chat. Nothing happens until you send it", NamedTextColor.RED)
            : Component.text(command)));
    }

    /** Chunks that someone painted over although they hold a build or are in a protected area. */
    private static List<Long> paintedOver(MapScreen.Scan scan, Level level, Map<Long, Painting.Mark> marks) {
        Selection s = scan.levels().get(level).with(marks);
        return marks.keySet().stream().filter(scan.saved()::contains)
            .filter(k -> s.kind(Chunks.x(k), Chunks.z(k)) == PreviewMap.Kind.ERASED && s.guarded(Chunks.x(k), Chunks.z(k)))
            .sorted().toList();
    }

    private static String places(List<Long> chunks) {
        return chunks.size() + (chunks.size() == 1 ? " chunk" : " chunks") + " with builds or in a protected area, such as at "
            + chunks.stream().limit(3).map(k -> (Chunks.x(k) * 16 + 8) + ", " + (Chunks.z(k) * 16 + 8)).collect(Collectors.joining(" and at "));
    }

    /** The last question before a level is chosen on the map. */
    void askIfSure(Player player, Level level) {
        PreviewCommand.Last last = previews.last();
        if (last == null || !last.canConfirm()) return;
        Map<Long, Painting.Mark> marks = plugin.painting().marks();
        List<Long> over = paintedOver(last.scan(), level, marks);
        boolean restarts = SelfStart.possible(plugin.getDataPath());

        TextColor color = over.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED;
        String yes = over.isEmpty() ? "Yes" : "Yes, remove those too";
        List<ActionButton> buttons = new ArrayList<>();
        if (restarts) buttons.add(button(yes + ", restart now", color, () -> chosen(player, level, last.scan(), marks, Set.of(PAINTED))));
        buttons.add(button(yes + ", at the next restart", color, () -> chosen(player, level, last.scan(), marks, Set.of(PAINTED, LATER))));
        ActionButton no = ActionButton.builder(Component.text("No, go back")).width(200).build();
        DialogBase question = DialogBase.builder(Component.text("Choose " + level + "?"))
            .body(explain(last.scan(), level, marks, over, restarts)).build();
        player.showDialog(Dialog.create(b -> b.empty().base(question).type(DialogType.multiAction(buttons, no, 1))));
    }

    private static List<DialogBody> explain(MapScreen.Scan scan, Level level, Map<Long, Painting.Mark> marks, List<Long> over, boolean restarts) {
        MapScreen screen = new MapScreen(scan, level, 0, 0);
        screen.painted(marks, true, false, false);
        long[] n = screen.counts();
        List<Component> lines = new ArrayList<>();
        lines.add(Component.text(level.describe()));
        lines.add(Component.text(String.format(Locale.ROOT, "%,d chunks become new land", n[0]), NamedTextColor.RED)
            .append(Component.text(String.format(Locale.ROOT, ", %,d stay", n[1]), NamedTextColor.GREEN)));
        if (!over.isEmpty())
            lines.add(Component.text("WARNING: you painted over " + places(over) + ". Everything there will be removed!", NamedTextColor.YELLOW));
        lines.add(Component.text("First comes a backup of the whole server. "
            + (restarts ? "The server restarts by itself and is back in a few minutes." : "It happens at the next restart."), NamedTextColor.GRAY));
        return lines.stream().<DialogBody>map(DialogBody::plainMessage).toList();
    }

    private ActionButton button(String label, TextColor color, Runnable click) {
        DialogAction action = DialogAction.customClick((answer, who) -> plugin.getServer().getScheduler().runTask(plugin, click),
            ClickCallback.Options.builder().uses(1).build());
        return ActionButton.builder(Component.text(label, color)).width(200).action(action).build();
    }

    /** Someone answered yes to what they saw: this scan with these marks. */
    private void chosen(Player player, Level level, MapScreen.Scan seen, Map<Long, Painting.Mark> marks, Set<String> agreed) {
        PreviewCommand.Last now = previews.last();
        if (!plugin.painting().marks().equals(marks) || now == null || now.scan() != seen) {
            player.sendMessage("The map changed in the meantime. Choose again.");
            return;
        }
        plugin.reloadConfig();
        plugin.background(player, () -> confirm(player, level.toString(), agreed));
    }
}
