package local.chunkrefresh;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

/**
 * The Paper versions that someone can choose for an update. Older ones are left out, because they can break the world.
 *
 * @param options first the one that runs now, then the recommended one if there is one, then the others
 * @param problem why only the one that runs now can be chosen, or null
 */
record PaperVersions(List<Option> options, String problem) {
    /** What people type instead of a version, to leave Paper alone. */
    static final String KEEP = "keep-version";

    enum Kind { KEEP, RECOMMENDED, STABLE, UNFINISHED }

    /** @param word what people type for it */
    record Option(Kind kind, String word, String label) {
        String note() {
            return switch (kind) {
                case KEEP -> "only refreshes the map";
                case RECOMMENDED -> "newest stable version, recommended";
                case STABLE -> "stable, but not the newest";
                case UNFINISHED -> "unfinished, can have bugs";
            };
        }

        TextColor color() {
            return switch (kind) {
                case KEEP -> NamedTextColor.AQUA;
                case RECOMMENDED -> NamedTextColor.GREEN;
                case STABLE -> NamedTextColor.WHITE;
                case UNFINISHED -> NamedTextColor.YELLOW;
            };
        }
    }

    /** Asks PaperMC what there is. Without an answer, the map can still be refreshed. */
    static PaperVersions find(ChunkRefresh plugin) throws InterruptedException {
        String running = plugin.getServer().getMinecraftVersion();
        try {
            ChunkRefresh.runningJar(ChunkRefresh.serverFolder());   // without it, no version can be installed
            List<PaperBuild> newest = new ArrayList<>();
            for (String version : PaperBuild.versions(PaperChoice.userAgent(plugin))) {
                if (PaperChoice.compareVersions(version, running) < 0) continue;
                PaperBuild build = PaperBuild.newest(version, PaperChoice.userAgent(plugin));
                if (build != null) newest.add(build);
            }
            return new PaperVersions(options(running, ChunkRefresh.runningBuild(), newest), null);
        } catch (IOException e) {
            return new PaperVersions(options(running, ChunkRefresh.runningBuild(), List.of()), Notices.reason(e));
        }
    }

    /** @param newest the newest build of each version */
    static List<Option> options(String running, int runningBuild, List<PaperBuild> newest) {
        List<PaperBuild> newer = newest.stream().filter(b -> PaperChoice.isNewer(b, running, runningBuild))
            .sorted(Comparator.comparing(PaperBuild::version, PaperChoice::compareVersions).reversed()).toList();
        PaperBuild recommended = newer.stream().filter(PaperBuild::stable).findFirst().orElse(null);
        List<Option> out = new ArrayList<>();
        out.add(new Option(Kind.KEEP, KEEP, "Keep " + running));
        if (recommended != null) out.add(new Option(Kind.RECOMMENDED, recommended.version(), name(recommended)));
        for (PaperBuild b : newer)
            if (b != recommended) out.add(new Option(b.stable() ? Kind.STABLE : Kind.UNFINISHED, b.version(), name(b)));
        return out;
    }

    private static String name(PaperBuild b) {
        return "Paper " + b.version() + " build " + b.id() + (b.stable() ? "" : " (" + b.channel().toLowerCase(Locale.ROOT) + ")");
    }

    /** What to know before choosing. */
    List<Component> intro() {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.text("New land is made by the version that you choose.", NamedTextColor.GRAY));
        if (problem != null)
            lines.add(Component.text("Other versions cannot be chosen now: " + problem, NamedTextColor.YELLOW));
        else if (options.size() == 1)
            lines.add(Component.text("You already have the newest version.", NamedTextColor.GRAY));
        else if (options.stream().noneMatch(o -> o.kind() == Kind.RECOMMENDED))
            lines.add(Component.text("There is no newer stable version yet.", NamedTextColor.GRAY));
        return lines;
    }
}
