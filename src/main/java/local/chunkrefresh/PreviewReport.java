package local.chunkrefresh;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * The result of a preview as chat lines, short enough to fit in an opened chat. Players see the details when they point at
 * something. The console cannot do that, so there the details are lines of their own.
 */
final class PreviewReport {
    /** @param why chunks that stay, by reason */
    record Level(String name, long removed, long stay, Map<PreviewMap.Kind, Integer> why, String map) {}

    private static final int MOST_PLACES = 3;
    private static final TextColor QUIET = NamedTextColor.GRAY, TITLE = NamedTextColor.GOLD, WARN = NamedTextColor.YELLOW;

    private final boolean hover;
    private final List<Component> lines = new ArrayList<>();

    /** @param hover whether the reader can point at text and click on it */
    PreviewReport(boolean hover) { this.hover = hover; }

    List<Component> lines() { return lines; }

    void title(double seconds) {
        lines.add(Component.empty());
        lines.add(Component.text("--- ChunkRefresh preview ---", TITLE, TextDecoration.BOLD)
            .append(plain(String.format(Locale.ROOT, "  %.1f s", seconds), NamedTextColor.DARK_GRAY)));
    }

    void places(double radius, List<String> places) {
        lines.add(Component.text(String.format(Locale.ROOT, "Always kept: %,.0f blocks around", radius), QUIET));
        int shown = hover && places.size() > MOST_PLACES ? MOST_PLACES : places.size();
        for (String p : places.subList(0, shown)) lines.add(Component.text("  " + p, NamedTextColor.WHITE));
        if (shown < places.size()) lines.add(details(Component.text("  and " + (places.size() - shown) + " more", QUIET), places));
        lines.add(Component.empty());
    }

    void painted(Map<Long, Painting.Mark> marks) {
        if (marks.isEmpty()) return;
        long keep = marks.values().stream().filter(m -> m == Painting.Mark.KEEP).count();
        lines.add(Component.text("Painted by hand: ", QUIET).append(Component.text(number(keep) + " keep, " + number(marks.size() - keep) + " renew", NamedTextColor.WHITE)));
        lines.add(Component.empty());
    }

    void level(Level l) {
        List<String> details = new ArrayList<>();
        details.add(Rules.describe(l.name));
        details.add("Stays, in chunks: " + (l.why.isEmpty() ? "nothing" : l.why.entrySet().stream()
            .map(e -> e.getKey().label.substring("KEPT: ".length()).toLowerCase(Locale.ROOT) + " " + number(e.getValue())).collect(Collectors.joining(", "))));
        details.add("Map: " + l.map);
        long all = Math.max(1, l.removed + l.stay);
        Component name = Component.text(upper(l.name), color(l.name), TextDecoration.BOLD).append(plain("  " + summary(l.name), QUIET));
        Component numbers = Component.text("  " + number(l.removed) + " renewed", NamedTextColor.RED)
            .append(Component.text(" (" + Math.round(l.removed * 100.0 / all) + "%)", QUIET))
            .append(Component.text("   " + number(l.stay) + " stay", NamedTextColor.GREEN));
        if (hover) {
            lines.add(details(name, details));
            lines.add(details(numbers, details));
        } else {
            lines.add(name);
            lines.add(numbers);
            details.stream().skip(1).forEach(d -> lines.add(Component.text("  " + d, QUIET)));
        }
    }

    void maps(String folder) {
        lines.add(Component.empty());
        lines.add(Component.text("Maps: ", QUIET).append(Component.text(folder, NamedTextColor.WHITE)));
        Component red = Component.text("  Red becomes new. ", QUIET);
        lines.add(!hover ? red : red.append(Component.text("Look, paint and choose: ", QUIET)).append(Component.text("[open the map]", NamedTextColor.AQUA, TextDecoration.BOLD)
            .clickEvent(ClickEvent.runCommand("/chunkrefresh map")).hoverEvent(HoverEvent.showText(Component.text("Opens a big map in front of you. It changes nothing", QUIET)))));
    }

    void paper(String label, String minecraft, List<String> plugins, String backup) {
        if (label != null) {
            lines.add(Component.text("Installs: ", QUIET).append(Component.text(label, NamedTextColor.WHITE)));
            if (!plugins.isEmpty()) {
                Component check = Component.text("  Check that your " + plugins.size() + " other plugins support " + minecraft, QUIET);
                lines.add(hover ? details(check, plugins) : check.append(Component.text(": " + String.join(", ", plugins))));
            }
        }
        lines.add(Component.text("Backup first: ", QUIET).append(Component.text(backup, NamedTextColor.WHITE)));
    }

    /** @param problem why it cannot be confirmed yet, or null */
    void next(List<String> levels, String problem) {
        lines.add(Component.empty());
        if (problem != null) lines.add(Component.text("Not yet: ", WARN, TextDecoration.BOLD).append(plain(problem, WARN)));
        Component choose = Component.text("Choose: ", QUIET);
        if (hover) {
            for (String l : levels) choose = choose.append(button(upper(l.substring(0, 1)) + l.substring(1), "/chunkrefresh confirm " + l, "Puts the command in your chat. Once you send it, the update is planned", color(l))).append(Component.space());
        } else {
            choose = choose.append(Component.text("/chunkrefresh confirm " + String.join(" | ", levels), NamedTextColor.WHITE));
        }
        lines.add(choose);
        lines.add(Component.text("Keep a red place: stand there, then ", QUIET).append(button("keep 200", "/chunkrefresh keep 200", "Keeps 200 blocks around you. Preview again afterwards")));
        lines.add(Component.text("Nothing has changed yet.", QUIET));
    }

    static Component heading(String text) { return Component.text("--- " + text + " ---", TITLE, TextDecoration.BOLD); }

    /** Runs a command at once. */
    static Component runButton(String text, String command, String help, TextColor color) {
        return Component.text("[" + text + "]", color, TextDecoration.BOLD).clickEvent(ClickEvent.runCommand(command)).hoverEvent(HoverEvent.showText(Component.text(help, QUIET)));
    }

    /** Puts a command in the player's chat, without sending it. */
    static Component button(String text, String command, String help, TextColor color) {
        return Component.text("[" + text + "]", color).clickEvent(ClickEvent.suggestCommand(command))
            .hoverEvent(HoverEvent.showText(Component.text(command, NamedTextColor.WHITE).append(Component.newline()).append(Component.text(help, QUIET))));
    }

    private Component button(String text, String command, String help) {
        return hover ? button(text, command, help, NamedTextColor.AQUA) : Component.text(command, NamedTextColor.WHITE);
    }

    private static Component details(Component line, List<String> details) {
        Component all = Component.empty();
        for (int i = 0; i < details.size(); i++) all = (i == 0 ? all : all.append(Component.newline())).append(Component.text(details.get(i), i == 0 ? NamedTextColor.WHITE : QUIET));
        return line.hoverEvent(HoverEvent.showText(all));
    }

    private static Component plain(String text, TextColor color) { return Component.text(text, color).decoration(TextDecoration.BOLD, false); }

    private static String summary(String level) {
        return switch (level) {
            case "careful" -> "keeps the most";
            case "balanced" -> "the normal choice";
            case "fresh" -> "most new land, far bases go!";
            default -> "your numbers from config.yml";
        };
    }

    private static TextColor color(String level) {
        return switch (level) {
            case "careful" -> NamedTextColor.GREEN;
            case "balanced" -> NamedTextColor.YELLOW;
            case "fresh" -> NamedTextColor.RED;
            default -> NamedTextColor.AQUA;
        };
    }

    private static String upper(String s) { return s.toUpperCase(Locale.ROOT); }

    private static String number(long n) { return String.format(Locale.ROOT, "%,d", n); }
}
