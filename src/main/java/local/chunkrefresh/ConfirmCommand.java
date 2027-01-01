package local.chunkrefresh;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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

    private static final String UNSTABLE_RISK = "It can still have bugs that crash the server or damage the world.";
    private static final int BUTTON_WIDTH = 200, VERSION_WIDTH = 330;

    private final ChunkRefresh plugin;
    private final PreviewCommand previews;
    private final BackupsCommand backups;

    ConfirmCommand(ChunkRefresh plugin, PreviewCommand previews, BackupsCommand backups) {
        this.plugin = plugin;
        this.previews = previews;
        this.backups = backups;
    }

    /**
     * @param wanted  the level as typed, or null if none was given
     * @param version such as 26.4.1, {@link PaperVersions#KEEP}, or null to ask
     * @param agreed  some of {@link #AGREED}
     */
    void confirm(CommandSender to, String wanted, String version, Set<String> agreed) throws IOException, InterruptedException {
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
            offer(to, "To do that: ", "remove those too", command(level, version, agreed, PAINTED));
            return;
        }
        if (version == null && PaperChoice.allowed(plugin)) {
            askVersion(to, level, agreed);
            return;
        }
        Plan plan = plans.get(level).withPaint(marks);
        PaperChoice paper;
        try {
            paper = PaperChoice.of(plugin, version == null ? PaperVersions.KEEP : version);
        } catch (IOException e) {
            to.sendMessage("Not confirmed: " + Notices.reason(e));
            to.sendMessage("Your preview is still there, so you can confirm again later without a new one, until the server restarts.");
            return;
        }
        Backups.deleteUnfinished(plan.backups(), Backups.unfinishedNote(plugin.getDataPath()));   // it only takes room
        try {
            Backups.checkSpace(ChunkRefresh.serverFolder(), plan.backups());
        } catch (IOException e) {
            to.sendMessage("Not confirmed: " + Notices.reason(e));
            return;
        }
        PaperBuild build = paper.build();
        if (paper.needsConsent(plugin) && !agreed.contains(UNSTABLE)) {
            to.sendMessage("Not confirmed. Paper " + build.version() + " has no stable version yet. The newest is build " + build.id()
                + " (" + build.channel() + "). " + UNSTABLE_RISK);
            offer(to, "Best is to wait for the stable version. To use this one anyway: ", "use it anyway", command(level, version, agreed, UNSTABLE));
            return;
        }
        if (build != null) {
            to.sendMessage("Downloading " + build.label() + "...");
            plan = paper.addTo(plan, plugin);
        }
        backups.announceCleanUp(to, plan);   // first, because nothing may be planned if this fails
        plan.save(Plan.file(plugin.getDataPath()));
        plugin.planned(to, "The update is planned, with level " + level + ".", SelfStart.possible(plugin.getDataPath()) && !agreed.contains(LATER));
    }

    private void askVersion(CommandSender to, Level level, Set<String> agreed) throws InterruptedException {
        to.sendMessage("Looking up the Paper versions...");
        PaperVersions versions = PaperVersions.find(plugin);
        to.sendMessage(PreviewReport.heading("Which Paper version do you want?"));
        versions.intro().forEach(to::sendMessage);
        for (PaperVersions.Option o : versions.options()) {
            String command = command(level, o.word(), agreed);
            to.sendMessage(to instanceof Player
                ? PreviewReport.button(o.label(), command, "Puts the command in your chat. Nothing happens until you send it", o.color())
                    .append(Component.text(" " + o.note(), NamedTextColor.GRAY))
                : Component.text(o.label() + ", " + o.note() + ": " + command));
        }
        to.sendMessage(Component.text("Nothing has changed yet.", NamedTextColor.GRAY));
    }

    /**
     * @param version null if nobody chose one yet
     * @param more    what to agree to besides what was agreed already
     */
    private static String command(Level level, String version, Set<String> agreed, String... more) {
        Stream<String> choice = Stream.of(level.toString(), version).filter(Objects::nonNull);
        return "/chunkrefresh confirm " + Stream.concat(choice, Stream.concat(agreed.stream(), Stream.of(more)).sorted())
            .collect(Collectors.joining(" "));
    }

    /** Shows the command that agrees to one more thing. */
    private static void offer(CommandSender to, String why, String label, String command) {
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

    /** The questions after a level is chosen on the map: first which Paper version, then whether they are sure. */
    void askOnMap(Player player, Level level) {
        plugin.reloadConfig();
        if (!PaperChoice.allowed(plugin)) {
            askIfSure(player, level, null);
            return;
        }
        plugin.background(player, () -> {
            PaperVersions versions = PaperVersions.find(plugin);
            List<ActionButton> buttons = versions.options().stream()
                .map(o -> button(o.label() + ": " + o.note(), VERSION_WIDTH, o.color(), () -> askIfSure(player, level, o))).toList();
            plugin.getServer().getScheduler().runTask(plugin, () -> show(player, "Which Paper version do you want?", versions.intro(), buttons));
        });
    }

    /** @param paper the version they chose, or null if there was nothing to choose */
    private void askIfSure(Player player, Level level, PaperVersions.Option paper) {
        PreviewCommand.Last last = previews.last();
        if (last == null || !last.canConfirm()) { player.sendMessage("The preview changed in the meantime. Run /chunkrefresh preview again."); return; }
        Map<Long, Painting.Mark> marks = plugin.painting().marks();
        List<Long> over = paintedOver(last.scan(), level, marks);
        boolean restarts = SelfStart.possible(plugin.getDataPath());

        TextColor color = over.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED;
        String yes = over.isEmpty() ? "Yes" : "Yes, remove those too";
        List<ActionButton> buttons = new ArrayList<>();
        if (restarts) buttons.add(button(yes + ", restart now", BUTTON_WIDTH, color, () -> chosen(player, level, paper, last.scan(), marks, false)));
        buttons.add(button(yes + ", at the next restart", BUTTON_WIDTH, color, () -> chosen(player, level, paper, last.scan(), marks, true)));
        List<Component> lines = explain(last.scan(), level, marks, over, restarts);
        if (paper != null) {
            boolean unfinished = paper.kind() == PaperVersions.Kind.UNFINISHED;
            lines.add(1, Component.text(paper.label() + (unfinished ? ". " + UNSTABLE_RISK : ": " + paper.note()), paper.color()));
        }
        show(player, "Choose " + level + "?", lines, buttons);
    }

    private static void show(Player player, String title, List<Component> lines, List<ActionButton> buttons) {
        ActionButton no = ActionButton.builder(Component.text("No, go back")).width(BUTTON_WIDTH).build();
        DialogBase question = DialogBase.builder(Component.text(title))
            .body(lines.stream().<DialogBody>map(DialogBody::plainMessage).toList()).build();
        player.showDialog(Dialog.create(b -> b.empty().base(question).type(DialogType.multiAction(buttons, no, 1))));
    }

    private static List<Component> explain(MapScreen.Scan scan, Level level, Map<Long, Painting.Mark> marks, List<Long> over, boolean restarts) {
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
        return lines;
    }

    private ActionButton button(String label, int width, TextColor color, Runnable click) {
        DialogAction action = DialogAction.customClick((answer, who) -> plugin.getServer().getScheduler().runTask(plugin, click),
            ClickCallback.Options.builder().uses(1).build());
        return ActionButton.builder(Component.text(label, color)).width(width).action(action).build();
    }

    /** Someone answered yes to what they saw: this version, and this scan with these marks. */
    private void chosen(Player player, Level level, PaperVersions.Option paper, MapScreen.Scan seen, Map<Long, Painting.Mark> marks,
                        boolean later) {
        PreviewCommand.Last now = previews.last();
        if (!plugin.painting().marks().equals(marks) || now == null || now.scan() != seen) {
            player.sendMessage("The map changed in the meantime. Choose again.");
            return;
        }
        Set<String> agreed = new HashSet<>(Set.of(PAINTED));
        if (later) agreed.add(LATER);
        if (paper != null && paper.kind() == PaperVersions.Kind.UNFINISHED) agreed.add(UNSTABLE);
        plugin.reloadConfig();
        plugin.background(player, () -> confirm(player, level.toString(), paper == null ? null : paper.word(), agreed));
    }
}
