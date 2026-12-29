package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import local.chunkrefresh.PreviewMap.Kind;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Scans the world, shows what each level would do, and remembers the result for the map and for confirm. Changes nothing in the world. */
final class PreviewCommand {
    /** How far a detail map reaches to each side, in chunks. */
    private static final int PART = 40;

    private final ChunkRefresh plugin;
    private volatile Last last;

    PreviewCommand(ChunkRefresh plugin) { this.plugin = plugin; }

    /**
     * What the last preview found.
     *
     * @param plans what each level would do. Empty once that no longer matches; the map can still be looked at
     */
    record Last(Chunks.Dimension dim, MapScreen.Scan scan, Map<Level, Plan> plans) {
        boolean canConfirm() { return !plans.isEmpty(); }
    }

    /** Null before the first preview since the server started. */
    Last last() { return last; }

    /** Makes sure that nobody confirms the last preview any more. */
    void forget() {
        Last before = last;
        if (before != null) last = new Last(before.dim, before.scan, Map.of());
        refreshMaps();
    }

    private void refreshMaps() { plugin.getServer().getScheduler().runTask(plugin, plugin.walls()::refresh); }

    /**
     * @param level  null for all levels
     * @param chosen the centers, or empty to use the spawns
     */
    void start(CommandSender to, Level level, double radius, List<SpawnFinder.Spot> chosen) {
        World world = plugin.overworld();
        Location spawn = world.getSpawnLocation();
        Path folder = plugin.overworldFolder();
        SpawnFinder finder = new SpawnFinder(world.getName(), world.getUID().toString());
        plugin.background(to, () -> {
            List<SpawnFinder.Spot> spots = new ArrayList<>(chosen);
            if (spots.isEmpty()) {
                spots.add(new SpawnFinder.Spot(spawn.getBlockX(), spawn.getBlockZ(), "world spawn"));
                if (plugin.getConfig().getBoolean("find-plugin-spawns", true)) {
                    Path plugins = plugin.getDataPath().toAbsolutePath().getParent();
                    spots.addAll(finder.find(plugins, Set.of("Spawnerino", "SimpleSpawn", plugin.getName())));
                }
            }
            preview(to, folder, spots, radius, level);
        });
    }

    private void preview(CommandSender to, Path world, List<SpawnFinder.Spot> spots, double radius, Level level)
        throws IOException, InterruptedException {
        forget();
        if (!world.toRealPath().startsWith(ChunkRefresh.serverFolder().toRealPath()))
            throw new IOException("the world is outside the server folder, so a backup would miss it: " + world);
        Map<Level, Rules> levels = levels(level);
        Path backups = usableBackupFolder();

        to.sendMessage("Scanning chunks, this can take a few minutes...");
        boolean player = to instanceof Player;
        List<KeepList.Area> areas = KeepList.load(plugin.keepFile());
        double[][] centers = Stream.concat(spots.stream().map(s -> new double[] {s.x(), s.z()}),
            areas.stream().map(a -> new double[] {a.x(), a.z(), a.radius()})).toArray(double[][]::new);
        Chunks.Dimension dim = Chunks.findOverworld(world);
        Terrain terrain = new Terrain(PreviewMap.blocksPerPixel(Chunks.longestSide(dim)), ChunkRefresh::mapColor);
        long started = System.nanoTime();
        List<Selection.Found> kept;
        try (ScanProgress progress = player ? ScanProgress.bar(to) : ScanProgress.lines(to::sendMessage, 5000)) {
            kept = Chunks.findProtected(dim, world, centers, radius, List.copyOf(levels.values()), ChunkRefresh.threads(),
                terrain, progress, to::sendMessage);
        }
        PreviewReport report = new PreviewReport(player);
        report.title((System.nanoTime() - started) / 1e9);
        report.places(radius, Stream.concat(spots.stream().map(s -> s.x() + ", " + s.z() + " (" + s.source() + ")"),
            areas.stream().map(a -> a + " (keep list)")).toList());

        Map<Level, Selection> selections = new LinkedHashMap<>();
        Map<Level, Plan> plans = new LinkedHashMap<>();
        levels.forEach((l, rules) -> {
            selections.put(l, new Selection(centers, radius, kept.get(selections.size()), Map.of()));
            plans.put(l, Plan.preview(world, centers, radius, rules, backups));
        });
        Set<Long> saved = drawLevels(report, dim, selections, terrain);
        String problem = reportPaper(report, backups);
        last = new Last(dim, new MapScreen.Scan(selections, saved, terrain), plans);
        refreshMaps();
        report.next(List.copyOf(plans.keySet()), problem);
        report.lines().forEach(to::sendMessage);
    }

    /** @param only null for all levels, with the numbers from config.yml if someone changed those */
    private Map<Level, Rules> levels(Level only) {
        Map<Level, Rules> levels = new LinkedHashMap<>();
        for (Level l : only == null ? Level.STANDARD : List.of(only)) levels.put(l, l.rules);
        Rules own = ownRules(plugin.getConfig());
        if (only == null && own.isCustom()) levels.put(Level.CUSTOM, own);
        return levels;
    }

    private static Rules ownRules(FileConfiguration config) {
        Rules.Builds builds = !config.getBoolean("keep-placed-blocks", true) ? Rules.Builds.NONE
            : config.getBoolean("keep-cave-torches", false) ? Rules.Builds.ALL : Rules.Builds.CLEAR;
        Rules own = new Rules(Math.max(0, config.getDouble("keep-played-minutes", 5)),
            Math.clamp(config.getInt("keep-buffer-chunks", 3), 0, 32),
            builds,
            Math.clamp(config.getInt("placed-blocks-buffer-chunks", 1), 0, 32),
            config.getBoolean("keep-entities", true) ? Rules.Entities.ALL : Rules.Entities.NONE);
        return config.contains("keep-cave-torches", true) ? own : own.fromOldConfig();
    }

    private Path usableBackupFolder() throws IOException {
        Path backups = plugin.backupFolder();
        if (ChunkRefresh.serverFolder().startsWith(backups)) throw new IOException("backup-folder cannot contain the server folder");
        Files.createDirectories(backups);
        if (!Files.isWritable(backups)) throw new IOException("cannot write to " + backups);
        return backups;
    }

    /**
     * Counts what each level does, and saves a picture of it.
     *
     * @return all saved chunks
     */
    private Set<Long> drawLevels(PreviewReport report, Chunks.Dimension dim, Map<Level, Selection> selections, Terrain terrain) throws IOException {
        Map<Long, Painting.Mark> marks = plugin.painting().marks();
        report.painted(marks);
        Set<Long> saved = new HashSet<>();
        for (var entry : selections.entrySet()) {
            Level level = entry.getKey();
            PreviewMap map = new PreviewMap(terrain, "LEVEL: " + level);
            Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
            long[] n = Chunks.trim(dim, entry.getValue().with(marks), false, (cx, cz, kind) -> {
                saved.add(Chunks.key(cx, cz));
                map.add(cx, cz, kind);
                counts.merge(kind, 1, Integer::sum);
            });
            counts.keySet().removeIf(k -> !k.stays());
            Path picture = plugin.getDataPath().resolve("preview-" + level + ".png");
            String where = picture.toString();
            try {
                map.save(picture);
            } catch (IOException e) {
                where = "could not be saved, " + Notices.reason(e);   // the update does not need it
            }
            report.level(new PreviewReport.Outcome(level, n[0], n[1], counts, where));
        }
        report.maps(plugin.getDataPath().toString());
        return saved;
    }

    /** @return why the update cannot be confirmed yet, or null. The maps are useful anyway, and confirm looks again */
    private String reportPaper(PreviewReport report, Path backups) throws IOException, InterruptedException {
        String problem = null;
        PaperBuild build = null;
        try {
            PaperChoice paper = PaperChoice.of(plugin);
            build = paper.build();
            if (paper.needsConsent(plugin)) problem = "Paper " + build.version() + " is not stable yet (" + build.channel() + "). Best is to wait.";
        } catch (IOException e) {
            problem = Notices.reason(e);
        }
        Path server = ChunkRefresh.serverFolder();
        List<String> otherPlugins = Arrays.stream(plugin.getServer().getPluginManager().getPlugins())
            .filter(p -> p != plugin).map(Plugin::getName).toList();
        report.paper(build == null ? null : build.label(), build == null ? null : build.version(), otherPlugins,
            Backups.gigabytes(Backups.folderSize(server, backups)) + " to " + server.relativize(backups));
        return problem;
    }

    /** @param at the {x, z} to look at, or null for where the player is */
    void openMap(Player player, int[] at) {
        Last now = last;
        if (now == null) { player.sendMessage("Run /chunkrefresh preview first. The map is forgotten when the server restarts."); return; }
        if (at == null && player.getWorld().equals(plugin.overworld())) {
            at = new int[] {player.getLocation().getBlockX(), player.getLocation().getBlockZ()};
        } else if (at == null) {
            double[] center = now.scan.levels().values().iterator().next().centers()[0];
            at = new int[] {(int) center[0], (int) center[1]};
        }
        plugin.walls().open(player, Level.BALANCED, at[0], at[1]);
    }

    /** Saves the surroundings of a place as pictures in full detail, one for each level. */
    void drawPictures(CommandSender to, int[] at) {
        plugin.background(to, () -> {
            Last now = last;
            if (now == null) { to.sendMessage("Run /chunkrefresh preview first."); return; }
            int cx = Math.floorDiv(at[0], 16), cz = Math.floorDiv(at[1], 16);
            Terrain terrain = new Terrain(1, ChunkRefresh::mapColor);
            List<int[]> there = Chunks.draw(now.dim, new int[] {cx - PART, cz - PART, cx + PART, cz + PART}, terrain, ChunkRefresh.threads());
            if (there.isEmpty()) { to.sendMessage("No saved chunks there."); return; }
            int side = PART * 32 + 16;
            to.sendMessage("Maps of the " + side + " by " + side + " blocks around " + at[0] + ", " + at[1] + ":");
            for (var level : now.scan.levels().entrySet()) {
                Selection selection = level.getValue().with(plugin.painting().marks());
                PreviewMap map = new PreviewMap(terrain, "LEVEL: " + level.getKey());
                for (int[] c : there) map.add(c[0], c[1], selection.kind(c[0], c[1]));
                Path picture = plugin.getDataPath().resolve("detail-" + level.getKey() + ".png");
                map.save(picture);
                to.sendMessage("  " + picture);
            }
        });
    }
}
