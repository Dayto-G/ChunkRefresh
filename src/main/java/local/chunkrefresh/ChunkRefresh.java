package local.chunkrefresh;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class ChunkRefresh extends JavaPlugin implements BasicCommand {
    private static final List<String> ACTIONS = List.of("preview", "map", "keep", "unkeep", "confirm", "cancel", "undo");

    private final AtomicBoolean busy = new AtomicBoolean();
    /** The last preview, from which "confirm" takes a level. */
    private volatile Prepared prepared;

    /** What the last preview decided, for drawing a part of it in detail. */
    private volatile Decided decided;

    /** What people painted on the map in the game. */
    private final Painting painting = new Painting();
    private MapWall walls;

    private record Decided(Chunks.Dimension dim, MapScreen.Scan scan) {}

    /** One plan per level, still without a Paper version. */
    private record Prepared(Map<String, Plan> plans) {}

    @Override
    public void onEnable() {
        saveDefaultConfig();
        registerCommand("chunkrefresh", "Update Paper and regenerate far-away chunks.", this);
        try {
            painting.load(Painting.file(getDataPath()));
        } catch (IOException e) {
            getLogger().warning("What was painted on the map is lost: " + reason(e));
        }
        walls = new MapWall(this, new MapWall.Host() {
            @Override public MapScreen.Scan scan() { return decided == null ? null : decided.scan; }

            @Override public boolean canConfirm() { return prepared != null; }

            @Override public Painting painting() { return painting; }

            @Override public Terrain read(int[] area, int blocksPerPixel) throws IOException {
                Terrain terrain = new Terrain(blocksPerPixel, ChunkRefresh::mapColor);
                Chunks.draw(decided.dim, area, terrain, threads());
                return terrain;
            }

            @Override public void choose(Player player, String level) { askIfSure(player, level); }
        });
        if (Files.exists(Plan.file(getDataPath()))) getLogger().warning("An update is waiting for the next restart.");
        if (Files.exists(Undo.file(getDataPath()))) getLogger().warning("An undo is waiting for the next restart.");
    }

    @Override public void onDisable() { if (walls != null) walls.closeAll(); }

    @Override public String permission() { return "chunkrefresh.use"; }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        String typed = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (args.length > 1 && args[0].equalsIgnoreCase("preview")) {
            int skip = args.length > 2 && isLevel(args[1]) ? 1 : 0;
            String last = args[args.length - 1].toLowerCase(Locale.ROOT);
            if (args.length == 2) return Stream.concat(Rules.LEVELS.stream(), Stream.of(getConfig().getString("radius", "1000"))).filter(s -> s.startsWith(last)).toList();
            if (args.length == 2 + skip) return List.of(getConfig().getString("radius", "1000"));
            return args.length == 3 + skip ? List.of("here") : List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("undo")) return List.of("confirm");
        if (args.length == 2 && args[0].equalsIgnoreCase("confirm")) {
            Prepared p = prepared;
            String last = args[1].toLowerCase(Locale.ROOT);
            return (p == null ? Rules.LEVELS : p.plans.keySet()).stream().filter(l -> l.startsWith(last)).toList();
        }
        if (args.length > 2 && args[0].equalsIgnoreCase("confirm")) return List.of("unstable", "painted");
        if (args.length == 2 && args[0].equalsIgnoreCase("map")) return List.of("picture", "close");
        return args.length > 1 ? List.of() : ACTIONS.stream().filter(a -> a.startsWith(typed)).toList();
    }

    @Override
    public void execute(CommandSourceStack source, String[] typed) {
        CommandSender to = source.getSender();
        String action = typed.length == 0 ? "" : typed[0].toLowerCase(Locale.ROOT);
        String level = action.equals("preview") && typed.length > 1 && isLevel(typed[1]) ? typed[1].toLowerCase(Locale.ROOT) : null;
        // Without the level, the other arguments are always in the same place.
        String[] args = level == null ? typed : Stream.concat(Stream.of(typed[0]), Arrays.stream(typed).skip(2)).toArray(String[]::new);
        if (action.equals("preview") && args.length <= 4) {
            reloadConfig();
            double radius;
            try {
                radius = args.length >= 2 ? Double.parseDouble(args[1]) : getConfig().getDouble("radius", 1000);
            } catch (NumberFormatException e) {
                radius = -1;
            }
            if (!(radius >= 0 && radius <= 30_000_000)) { to.sendMessage("The radius must be a number of blocks, such as 1000."); return; }
            double r = radius;
            World world = getServer().getWorlds().getFirst();
            Location spawn = world.getSpawnLocation();
            Path folder = overworldFolder();
            List<SpawnFinder.Spot> chosen;
            try {
                chosen = chosenSpots(source, args, world);
            } catch (IllegalArgumentException e) {
                to.sendMessage(e.getMessage());
                return;
            }
            SpawnFinder finder = new SpawnFinder(world.getName(), world.getUID().toString());
            background(to, () -> {
                List<SpawnFinder.Spot> spots = new java.util.ArrayList<>(chosen);
                if (spots.isEmpty()) {
                    spots.add(new SpawnFinder.Spot(spawn.getBlockX(), spawn.getBlockZ(), "world spawn"));
                    if (getConfig().getBoolean("find-plugin-spawns", true))
                        spots.addAll(finder.find(getDataPath().toAbsolutePath().getParent(), Set.of("Spawnerino", "SimpleSpawn", getName())));
                }
                preview(to, folder, spots, r, level);
            });
        } else if (action.equals("map") && args.length == 2 && args[1].equalsIgnoreCase("close") && to instanceof Player p) {
            walls.close(p);
        } else if (action.equals("map") && (args.length == 1 || args.length == 3) && to instanceof Player p) {
            openMap(p, args);
        } else if (action.equals("map") && args.length >= 2 && args[1].equalsIgnoreCase("picture") && (args.length == 2 || args.length == 4)) {
            drawPart(source, Stream.concat(Stream.of("map"), Arrays.stream(args).skip(2)).toArray(String[]::new));
        } else if (action.equals("map") && (args.length == 1 || args.length == 3)) {
            drawPart(source, args);
        } else if (action.equals("keep") && args.length >= 2 || action.equals("unkeep") && args.length == 2) {
            editKeepList(source, action.equals("keep"), args);
        } else if (action.equals("confirm") && Arrays.stream(args).skip(2).allMatch(a -> a.equalsIgnoreCase("unstable") || a.equalsIgnoreCase("painted"))) {
            reloadConfig();   // someone may just have changed allow-unstable
            background(to, () -> confirm(to, args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : null, Set.copyOf(Arrays.stream(args).skip(2).map(a -> a.toLowerCase(Locale.ROOT)).distinct().toList())));
        } else if (action.equals("cancel") && args.length == 1) {
            background(to, () -> {
                forgetPreview();
                boolean update = Files.deleteIfExists(Plan.file(getDataPath())), undo = Files.deleteIfExists(Undo.file(getDataPath()));
                to.sendMessage(undo ? "The waiting undo is cancelled." : update ? "The waiting update is cancelled." : "Nothing was waiting.");
            });
        } else if (action.equals("undo") && (args.length == 1 || args.length == 2 && args[1].equalsIgnoreCase("confirm"))) {
            Path folder = overworldFolder();
            background(to, () -> undo(to, folder, args.length == 2));
        } else {
            to.sendMessage("/chunkrefresh preview [radius] [x z | here] - scan the world and draw a map for each level. Changes nothing");
            to.sendMessage("The level says what stays outside the radius:");
            Rules.LEVELS.forEach(l -> to.sendMessage("  " + Rules.describe(l)));
            to.sendMessage("/chunkrefresh map [x z] - open the map of the last preview in front of you, to look, paint and choose");
            to.sendMessage("/chunkrefresh map picture [x z] - save one place of it as a picture in full detail");
            to.sendMessage("/chunkrefresh keep <radius> [x z] - always keep an area, by default around you");
            to.sendMessage("/chunkrefresh keep list - show those areas");
            to.sendMessage("/chunkrefresh unkeep <number> - take one off the list");
            to.sendMessage("/chunkrefresh confirm <level> [unstable] [painted] - do it at the next restart. \"unstable\" also accepts an unfinished Paper version, \"painted\" also removes builds you painted over");
            to.sendMessage("/chunkrefresh cancel - call it off");
            to.sendMessage("/chunkrefresh undo - go back to how the server was before the last update");
        }
    }

    private static boolean isLevel(String s) { return Rules.LEVELS.contains(s.toLowerCase(Locale.ROOT)); }

    /** Coordinates from the command, or else from config.yml. Empty means: use the spawns. */
    private List<SpawnFinder.Spot> chosenSpots(CommandSourceStack source, String[] args, World overworld) {
        if (args.length == 3 && args[2].equalsIgnoreCase("here")) {
            if (!(source.getSender() instanceof Player p) || !p.getWorld().equals(overworld))
                throw new IllegalArgumentException("\"here\" only works for a player standing in the overworld.");
            return List.of(new SpawnFinder.Spot(p.getLocation().getBlockX(), p.getLocation().getBlockZ(), "where you stand"));
        }
        if (args.length == 4) return List.of(SpawnFinder.Spot.parse(args[2] + "," + args[3], "from the command"));
        if (args.length == 3) throw new IllegalArgumentException("Give both x and z, such as: /chunkrefresh preview 1000 250 -400");
        return getConfig().getStringList("centers").stream().map(s -> SpawnFinder.Spot.parse(s, "config.yml")).toList();
    }

    private void openMap(Player player, String[] args) {
        Decided last = decided;
        if (last == null) { player.sendMessage("Run /chunkrefresh preview first. The map is forgotten when the server restarts."); return; }
        Location at = player.getLocation();
        double[] spawn = last.scan.levels().values().iterator().next().centers()[0];
        boolean overworld = player.getWorld().equals(getServer().getWorlds().getFirst());
        try {
            int x = args.length == 3 ? Integer.parseInt(args[1]) : overworld ? at.getBlockX() : (int) spawn[0];
            int z = args.length == 3 ? Integer.parseInt(args[2]) : overworld ? at.getBlockZ() : (int) spawn[1];
            walls.open(player, "balanced", x, z);
        } catch (NumberFormatException e) {
            player.sendMessage("Use whole numbers, such as: /chunkrefresh map 1500 -300");
        }
    }

    /** Chunks that someone painted over although they hold a build or are in a protected area. */
    private static List<Long> paintedOver(MapScreen.Scan scan, String level, Map<Long, Painting.Mark> marks) {
        Selection s = scan.levels().get(level).with(marks);
        return marks.keySet().stream().filter(k -> scan.saved().contains(k) && s.kind((int) (k >> 32), (int) (long) k) == PreviewMap.Kind.ERASED
            && s.guarded((int) (k >> 32), (int) (long) k)).sorted().toList();
    }

    private static String places(List<Long> chunks) {
        return chunks.size() + (chunks.size() == 1 ? " chunk" : " chunks") + " with builds or in a protected area, such as at " + chunks.stream().limit(3)
            .map(k -> ((int) (k >> 32) * 16 + 8) + ", " + ((int) (long) k * 16 + 8)).collect(Collectors.joining(" and at "));
    }

    /** The last question before a level is chosen on the map. */
    private void askIfSure(Player player, String level) {
        Decided last = decided;
        if (last == null || prepared == null) return;
        Map<Long, Painting.Mark> marks = painting.marks();
        MapScreen screen = new MapScreen(last.scan, level, 0, 0);
        screen.painted(marks, true, false, false);
        long[] n = screen.counts();
        List<Long> over = paintedOver(last.scan, level, marks);
        List<DialogBody> text = new java.util.ArrayList<>();
        text.add(DialogBody.plainMessage(Component.text(Rules.LEVELS.contains(level) ? Rules.describe(level) : "custom: your numbers from config.yml")));
        text.add(DialogBody.plainMessage(Component.text(String.format(Locale.ROOT, "%,d chunks become new land", n[0]), NamedTextColor.RED)
            .append(Component.text(String.format(Locale.ROOT, ", %,d stay", n[1]), NamedTextColor.GREEN))));
        if (!over.isEmpty()) text.add(DialogBody.plainMessage(Component.text("WARNING: you painted over " + places(over) + ". Everything there will be removed!", NamedTextColor.YELLOW)));
        text.add(DialogBody.plainMessage(Component.text("It happens at the next restart, after a backup of the whole server. Until then /chunkrefresh cancel calls it off.", NamedTextColor.GRAY)));
        ActionButton yes = ActionButton.builder(Component.text(over.isEmpty() ? "Yes, choose " + level : "Yes, remove those too", over.isEmpty() ? NamedTextColor.GREEN : NamedTextColor.RED)).width(170)
            .action(DialogAction.customClick((answer, who) -> getServer().getScheduler().runTask(this, () -> {
                if (!painting.marks().equals(marks) || decided != last) { player.sendMessage("The map changed in the meantime. Choose again."); return; }
                reloadConfig();
                background(player, () -> confirm(player, level, Set.of("painted")));
            }), ClickCallback.Options.builder().uses(1).build())).build();
        ActionButton no = ActionButton.builder(Component.text("No, go back")).width(170).build();
        player.showDialog(Dialog.create(b -> b.empty().base(DialogBase.builder(Component.text("Choose " + level + "?")).body(text).build()).type(DialogType.confirmation(yes, no))));
    }

    private void drawPart(CommandSourceStack source, String[] args) {
        CommandSender to = source.getSender();
        int x, z;
        try {
            if (args.length == 3) {
                x = Integer.parseInt(args[1]);
                z = Integer.parseInt(args[2]);
            } else if (to instanceof Player p && p.getWorld().equals(getServer().getWorlds().getFirst())) {
                x = p.getLocation().getBlockX();
                z = p.getLocation().getBlockZ();
            } else {
                to.sendMessage("Stand in the overworld, or give coordinates: /chunkrefresh map 1500 -300");
                return;
            }
        } catch (NumberFormatException e) {
            to.sendMessage("Use whole numbers, such as: /chunkrefresh map 1500 -300");
            return;
        }
        background(to, () -> {
            Decided last = decided;
            if (last == null) { to.sendMessage("Run /chunkrefresh preview first."); return; }
            int cx = Math.floorDiv(x, 16), cz = Math.floorDiv(z, 16);
            int[] area = {cx - PART, cz - PART, cx + PART, cz + PART};
            Terrain terrain = new Terrain(1, ChunkRefresh::mapColor);
            List<int[]> there = Chunks.draw(last.dim, area, terrain, threads());
            if (there.isEmpty()) { to.sendMessage("No saved chunks there."); return; }
            to.sendMessage("Maps of the " + (PART * 32 + 16) + " by " + (PART * 32 + 16) + " blocks around " + x + ", " + z + ":");
            for (String level : last.scan.levels().keySet()) {
                Selection selection = last.scan.levels().get(level).with(painting.marks());
                PreviewMap map = new PreviewMap(terrain, "LEVEL: " + level);
                for (int[] c : there) map.add(c[0], c[1], selection.kind(c[0], c[1]));
                Path picture = getDataPath().resolve("detail-" + level + ".png");
                map.save(picture);
                to.sendMessage("  " + picture);
            }
        });
    }

    /** How far a detail map reaches to each side, in chunks. */
    private static final int PART = 40;

    /** Half of the cores at most, to leave some for the players. */
    private static int threads() { return Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4); }

    /** The color of a block on the game's own maps, or 0 if those look through it. */
    private static int mapColor(String block) {
        try {
            return org.bukkit.Bukkit.createBlockData(block).getMapColor().asRGB();
        } catch (IllegalArgumentException e) {
            return 0;   // not a block of this version
        }
    }

    private java.io.File keepFile() { return getDataPath().resolve("keep.yml").toFile(); }

    private void editKeepList(CommandSourceStack source, boolean add, String[] args) {
        CommandSender to = source.getSender();
        boolean list = add && args.length == 2 && args[1].equalsIgnoreCase("list");
        KeepList.Area area = null;
        int number = 0;
        try {
            if (!add) number = Integer.parseInt(args[1]);
            else if (!list) {
                int radius = Integer.parseInt(args[1]);
                if (radius < 0 || radius > 30_000_000) throw new NumberFormatException();
                if (args.length == 4) {
                    area = new KeepList.Area(Integer.parseInt(args[2]), Integer.parseInt(args[3]), radius);
                } else if (args.length == 2 && to instanceof Player p && p.getWorld().equals(getServer().getWorlds().getFirst())) {
                    area = new KeepList.Area(p.getLocation().getBlockX(), p.getLocation().getBlockZ(), radius);
                } else {
                    to.sendMessage("Stand in the overworld, or give coordinates: /chunkrefresh keep 200 1500 -300");
                    return;
                }
            }
        } catch (NumberFormatException e) {
            to.sendMessage("Use whole numbers, such as: /chunkrefresh keep 200");
            return;
        }
        KeepList.Area added = area;
        int remove = number;
        background(to, () -> {
            List<KeepList.Area> areas = KeepList.load(keepFile());
            if (list) {
                if (areas.isEmpty()) to.sendMessage("The keep list is empty.");
                for (int i = 0; i < areas.size(); i++) to.sendMessage((i + 1) + ". " + areas.get(i));
                return;
            }
            if (add) {
                areas.add(added);
            } else if (remove < 1 || remove > areas.size()) {
                to.sendMessage("No area has that number. See /chunkrefresh keep list");
                return;
            }
            KeepList.Area changed = add ? added : areas.remove(remove - 1);
            KeepList.save(keepFile(), areas);
            forgetPreview();   // it no longer matches
            to.sendMessage((add ? "Always keeping " : "No longer keeping ") + changed + (Files.exists(Plan.file(getDataPath()))
                ? ". The update that is already confirmed does not include this. Run preview and confirm again." : "."));
        });
    }

    /** The map can still be looked at. */
    private void forgetPreview() {
        prepared = null;
        getServer().getScheduler().runTask(this, walls::refresh);
    }

    private interface Job { void run() throws IOException, InterruptedException; }

    private void background(CommandSender to, Job job) {
        if (!busy.compareAndSet(false, true)) { to.sendMessage("Still working on the previous command."); return; }
        getServer().getAsyncScheduler().runNow(this, task -> {
            try {
                job.run();
            } catch (IOException | RuntimeException e) {
                to.sendMessage("Stopped: " + reason(e));
                getLogger().log(java.util.logging.Level.WARNING, "Command failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                busy.set(false);
            }
        });
    }

    private void preview(CommandSender to, Path world, List<SpawnFinder.Spot> spots, double radius, String level) throws IOException, InterruptedException {
        forgetPreview();
        Path server = Path.of("").toAbsolutePath();
        if (!world.toRealPath().startsWith(server.toRealPath()))
            throw new IOException("the world is outside the server folder, so a backup would miss it: " + world);
        Rules custom = new Rules(Math.max(0, getConfig().getDouble("keep-played-minutes", 5)),
            Math.clamp(getConfig().getInt("keep-buffer-chunks", 3), 0, 32),
            !getConfig().getBoolean("keep-placed-blocks", true) ? Rules.Builds.NONE
                : getConfig().getBoolean("keep-cave-torches", false) ? Rules.Builds.ALL : Rules.Builds.CLEAR,
            Math.clamp(getConfig().getInt("placed-blocks-buffer-chunks", 1), 0, 32),
            getConfig().getBoolean("keep-entities", true) ? Rules.Entities.ALL : Rules.Entities.NONE);
        if (!getConfig().contains("keep-cave-torches", true)) custom = custom.fromOldConfig();
        Map<String, Rules> levels = new LinkedHashMap<>();
        for (String l : level == null ? Rules.LEVELS : List.of(level)) levels.put(l, Rules.of(l));
        if (level == null && custom.isCustom()) levels.put(Rules.CUSTOM, custom);
        Path backups = server.resolve(getConfig().getString("backup-folder", "update-backups")).normalize();
        if (server.startsWith(backups)) throw new IOException("backup-folder cannot contain the server folder");
        Files.createDirectories(backups);
        if (!Files.isWritable(backups)) throw new IOException("cannot write to " + backups);

        to.sendMessage("Scanning chunks, this can take a few minutes...");
        List<KeepList.Area> areas = KeepList.load(keepFile());
        double[][] centers = Stream.concat(spots.stream().map(s -> new double[] {s.x(), s.z()}),
            areas.stream().map(a -> new double[] {a.x(), a.z(), a.radius()})).toArray(double[][]::new);
        Chunks.Dimension dim = Chunks.findOverworld(world);
        Terrain terrain = new Terrain(PreviewMap.blocksPerPixel(Chunks.longestSide(dim)), ChunkRefresh::mapColor);
        long started = System.nanoTime();
        List<Selection.Found> kept;
        try (ScanProgress progress = to instanceof Player ? ScanProgress.bar(to) : ScanProgress.lines(to::sendMessage, 5000)) {
            kept = Chunks.findProtected(dim, world, centers, radius, List.copyOf(levels.values()), threads(), terrain, progress, to::sendMessage);
        }
        PreviewReport report = new PreviewReport(to instanceof Player);
        report.title((System.nanoTime() - started) / 1e9);
        report.places(radius, Stream.concat(spots.stream().map(s -> s.x() + ", " + s.z() + " (" + s.source() + ")"),
            areas.stream().map(a -> a + " (keep list)")).toList());

        Map<Long, Painting.Mark> marks = painting.marks();
        report.painted(marks);
        Map<String, Selection> byLevel = new LinkedHashMap<>();
        for (String l : levels.keySet()) byLevel.put(l, new Selection(centers, radius, kept.get(byLevel.size()), Map.of()));
        Set<Long> chunks = new java.util.HashSet<>();
        for (String l : levels.keySet()) {
            PreviewMap map = new PreviewMap(terrain, "LEVEL: " + l);
            Map<PreviewMap.Kind, Integer> counts = new EnumMap<>(PreviewMap.Kind.class);
            long[] n = Chunks.trim(dim, byLevel.get(l).with(marks), false, (cx, cz, kind) -> {
                chunks.add(Chunks.key(cx, cz));
                map.add(cx, cz, kind);
                counts.merge(kind, 1, Integer::sum);
            });
            counts.keySet().removeIf(k -> !k.stays());
            Path picture = getDataPath().resolve("preview-" + l + ".png");
            String saved = picture.toString();
            try {
                map.save(picture);
            } catch (IOException e) {
                saved = "could not be saved, " + reason(e);   // the update does not need it
            }
            report.level(new PreviewReport.Level(l, n[0], n[1], counts, saved));
        }
        report.maps(getDataPath().toString());

        String problem = null;   // the maps are useful anyway, and confirm looks again
        PaperBuild build = null;
        try {
            Paper paper = choosePaper(server);
            build = paper.build;
            if (needsConsent(paper)) problem = "Paper " + build.version() + " is not stable yet (" + build.channel() + "). Best is to wait.";
        } catch (IOException e) {
            problem = reason(e);
        }
        report.paper(build == null ? null : build.label(), build == null ? null : build.version(),
            Arrays.stream(getServer().getPluginManager().getPlugins()).filter(p -> p != this).map(Plugin::getName).toList(),
            PendingUpdate.gigabytes(PendingUpdate.folderSize(server, backups)) + " to " + server.relativize(backups));
        Map<String, Plan> plans = new LinkedHashMap<>();
        for (var l : levels.entrySet())
            plans.put(l.getKey(), new Plan(world, centers, radius, l.getValue(), Map.of(), backups, "", "", "", "", ""));
        decided = new Decided(dim, new MapScreen.Scan(byLevel, chunks, terrain));
        prepared = new Prepared(plans);
        getServer().getScheduler().runTask(this, walls::refresh);
        report.next(List.copyOf(plans.keySet()), problem);
        report.lines().forEach(to::sendMessage);
    }

    /** What the update installs. Without a build, it leaves Paper alone. */
    private record Paper(PaperBuild build, String jar) {}

    /** Fails with what the server owner has to know if there is no version to install. */
    private Paper choosePaper(Path server) throws IOException, InterruptedException {
        if (!getConfig().getBoolean("update-paper", true)) return new Paper(null, "");
        String target = getConfig().getString("target-version", "");
        if (!target.matches("\\d+(\\.\\d+)+")) throw new IOException("target-version in config.yml must look like 26.4.1.");
        if (compareVersions(target, getServer().getMinecraftVersion()) < 0)
            throw new IOException("a world cannot go back from " + getServer().getMinecraftVersion() + " to " + target + ".");
        String jar = runningJar(server);
        PaperBuild build = PaperBuild.newest(target, userAgent());
        return new Paper(build, jar);
    }

    /** Whether someone has to agree first, because PaperMC does not call this version stable. */
    private boolean needsConsent(Paper paper) {
        return paper.build != null && !paper.build.stable() && !getConfig().getBoolean("allow-unstable", false);
    }

    private static String unfinished(PaperBuild build) {
        return "Paper " + build.version() + " has no stable version yet. The newest is build " + build.id() + " (" + build.channel()
            + "). It can still have bugs that crash the server or damage the world.";
    }

    private static String reason(Exception e) { return e.getMessage() == null ? e.toString() : e.getMessage(); }

    /** @param agreed "unstable" for an unfinished Paper version, "painted" for removing builds that someone painted over */
    private void confirm(CommandSender to, String level, Set<String> agreed) throws IOException, InterruptedException {
        Prepared p = prepared;
        if (p == null) {
            to.sendMessage(Files.exists(Plan.file(getDataPath())) ? "An update is already confirmed. It happens at the next restart."
                : "There is no preview to confirm. A preview is forgotten when the server restarts or the keep list changes. Run /chunkrefresh preview again.");
            return;
        }
        if (level == null && p.plans.size() == 1) level = p.plans.keySet().iterator().next();
        if (Files.exists(Undo.file(getDataPath()))) { to.sendMessage("An undo is waiting for the next restart. Run /chunkrefresh cancel first."); return; }
        Plan plan = level == null ? null : p.plans.get(level);
        if (plan == null) {
            to.sendMessage((level == null ? "Which level?" : "The last preview has no level " + level + ".") + " Use: /chunkrefresh confirm " + String.join(" | ", p.plans.keySet()));
            return;
        }
        Map<Long, Painting.Mark> marks = painting.marks();
        List<Long> over = paintedOver(decided.scan, level, marks);
        if (!over.isEmpty() && !agreed.contains("painted")) {
            to.sendMessage("Not confirmed. On the map you painted over " + places(over) + ". Everything there would be removed.");
            offer(to, "To do that: ", "remove those too", level, agreed, "painted");
            return;
        }
        Paper paper;
        try {
            paper = choosePaper(Path.of("").toAbsolutePath());
        } catch (IOException e) {
            to.sendMessage("Not confirmed: " + reason(e));
            to.sendMessage("Your preview is still there, so you can confirm again later without a new one, until the server restarts.");
            return;
        }
        PaperBuild build = paper.build;
        if (needsConsent(paper) && !agreed.contains("unstable")) {
            to.sendMessage("Not confirmed. " + unfinished(build));
            offer(to, "Best is to wait for the stable version. To use this one anyway: ", "use it anyway", level, agreed, "unstable");
            return;
        }
        if (build != null) {
            String name = "paper-" + build.version() + "-" + build.id() + ".jar";
            to.sendMessage("Downloading " + build.label() + "...");
            build.download(getDataPath().resolve(name), userAgent());
            plan = new Plan(plan.world(), plan.centers(), plan.radius(), plan.rules(), marks, plan.backups(), paper.jar, name, build.sha256(), build.label(), "");
        } else {
            plan = new Plan(plan.world(), plan.centers(), plan.radius(), plan.rules(), marks, plan.backups(), "", "", "", "", "");
        }
        plan.save(Plan.file(getDataPath()));
        forgetPreview();
        to.sendMessage("Ready, with level " + level + ". Restart the server when it suits you. The next start makes the backup and removes the chunks"
            + (build == null ? "." : ", then stops. Start it once more to run the new version."));
    }

    /** Shows the command that agrees to one more thing. */
    private static void offer(CommandSender to, String why, String label, String level, Set<String> agreed, String word) {
        String command = "/chunkrefresh confirm " + level + " " + Stream.concat(agreed.stream(), Stream.of(word)).sorted().collect(Collectors.joining(" "));
        to.sendMessage(Component.text(why).append(to instanceof Player
            ? PreviewReport.button(label, command, "Puts the command in your chat. Nothing happens until you send it", NamedTextColor.RED) : Component.text(command)));
    }

    private Path overworldFolder() {
        return getServer().getWorldContainer().toPath().resolve(getServer().getWorlds().getFirst().getName()).toAbsolutePath().normalize();
    }

    private void undo(CommandSender to, Path world, boolean sure) throws IOException {
        Path server = Path.of("").toAbsolutePath(), finished = Undo.finishedUpdate(getDataPath());
        if (!Files.exists(finished)) { to.sendMessage("There is no finished update to undo."); return; }
        if (Files.exists(Plan.file(getDataPath()))) { to.sendMessage("Another update is waiting for the next restart. Run /chunkrefresh cancel first."); return; }
        Plan done = Plan.load(finished);
        Path backup = Path.of(done.finishedBackup());
        if (!Files.isDirectory(backup)) { to.sendMessage("The backup from before the update is gone: " + backup); return; }
        String version = Undo.versionOf(backup.resolve(server.relativize(world)));
        boolean bringsPaper;
        try {
            bringsPaper = Files.isRegularFile(backup.resolve(runningJar(server)));
        } catch (IOException e) {
            bringsPaper = false;   // started from somewhere else, such as by Docker
        }
        if (!sure) {
            to.sendMessage("Undo puts the whole server back to backup " + backup.getFileName() + ", with Minecraft " + version + ".");
            to.sendMessage("EVERYTHING SINCE THEN IS LOST, for all players: builds, items, explored land, in every world, and changes to other plugins.");
            to.sendMessage("The present state is saved first, which takes " + PendingUpdate.gigabytes(PendingUpdate.folderSize(server, done.backups())) + " in " + done.backups());
            if (!bringsPaper) to.sendMessage("The Paper version of this server is chosen outside the server folder. The undo only starts once you put Paper " + version + " back there.");
            to.sendMessage("If you are sure: /chunkrefresh undo confirm");
            return;
        }
        new Undo(backup, world, version, bringsPaper, done.backups(), "").save(Undo.file(getDataPath()));
        forgetPreview();
        to.sendMessage("Ready. The undo happens at the next restart, before the world opens" + (bringsPaper
            ? ". The server then stops. Start it once more to run Minecraft " + version + "." : ". Put Paper " + version + " back before you start the server again."));
        to.sendMessage("Changed your mind? /chunkrefresh cancel");
    }

    private String userAgent() { return getConfig().getString("user-agent", "ChunkRefresh/1.0"); }

    /** The jar this server was started with. Paperclip runs Paper inside the same Java process. */
    private static String runningJar(Path server) throws IOException {
        Path jar = server.resolve(System.getProperty("java.class.path", "")).normalize();
        if (!jar.toString().endsWith(".jar") || !Files.isRegularFile(jar) || !jar.startsWith(server))
            throw new IOException("cannot tell which jar starts this server. Set update-paper to false and replace the jar yourself.");
        return server.relativize(jar).toString();
    }

    static int compareVersions(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (c != 0) return c;
        }
        return 0;
    }
}
