package local.chunkrefresh;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class ChunkRefresh extends JavaPlugin implements BasicCommand {
    private static final List<String> ACTIONS = List.of("preview", "keep", "unkeep", "confirm", "cancel");

    private final AtomicBoolean busy = new AtomicBoolean();
    /** The last preview, which is what "confirm" confirms. */
    private volatile Prepared prepared;

    private record Prepared(Plan plan, PaperBuild build) {}

    @Override
    public void onEnable() {
        saveDefaultConfig();
        registerCommand("chunkrefresh", "Update Paper and regenerate far-away chunks.", this);
        if (Files.exists(Plan.file(getDataPath()))) getLogger().warning("An update is waiting for the next restart.");
    }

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
            Path folder = getServer().getWorldContainer().toPath().resolve(world.getName()).toAbsolutePath().normalize();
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
        } else if (action.equals("keep") && args.length >= 2 || action.equals("unkeep") && args.length == 2) {
            editKeepList(source, action.equals("keep"), args);
        } else if (action.equals("confirm") && args.length == 1) {
            background(to, () -> confirm(to));
        } else if (action.equals("cancel") && args.length == 1) {
            background(to, () -> {
                prepared = null;
                to.sendMessage(Files.deleteIfExists(Plan.file(getDataPath())) ? "The waiting update is cancelled." : "No update was waiting.");
            });
        } else {
            to.sendMessage("/chunkrefresh preview [level] [radius] [x z | here] - show what an update would do. Changes nothing");
            to.sendMessage("The level says what stays outside the radius. Without one it is balanced, or your numbers in config.yml:");
            Rules.LEVELS.forEach(l -> to.sendMessage("  " + Rules.describe(l)));
            to.sendMessage("/chunkrefresh keep <radius> [x z] - always keep an area, by default around you");
            to.sendMessage("/chunkrefresh keep list - show those areas");
            to.sendMessage("/chunkrefresh unkeep <number> - take one off the list");
            to.sendMessage("/chunkrefresh confirm - do it at the next restart");
            to.sendMessage("/chunkrefresh cancel - call it off");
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
            prepared = null;   // the preview no longer matches
            to.sendMessage((add ? "Always keeping " : "No longer keeping ") + changed + (Files.exists(Plan.file(getDataPath()))
                ? ". The update that is already confirmed does not include this. Run preview and confirm again." : "."));
        });
    }

    private interface Job { void run() throws IOException, InterruptedException; }

    private void background(CommandSender to, Job job) {
        if (!busy.compareAndSet(false, true)) { to.sendMessage("Still working on the previous command."); return; }
        getServer().getAsyncScheduler().runNow(this, task -> {
            try {
                job.run();
            } catch (IOException | RuntimeException e) {
                to.sendMessage("Stopped: " + e.getMessage());
                getLogger().log(java.util.logging.Level.WARNING, "Command failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                busy.set(false);
            }
        });
    }

    private void preview(CommandSender to, Path world, List<SpawnFinder.Spot> spots, double radius, String level) throws IOException, InterruptedException {
        prepared = null;
        Path server = Path.of("").toAbsolutePath();
        if (!world.toRealPath().startsWith(server.toRealPath()))
            throw new IOException("the world is outside the server folder, so a backup would miss it: " + world);
        Rules rules = new Rules(Math.max(0, getConfig().getDouble("keep-played-minutes", 5)),
            Math.clamp(getConfig().getInt("keep-buffer-chunks", 3), 0, 32),
            !getConfig().getBoolean("keep-placed-blocks", true) ? Rules.Builds.NONE
                : getConfig().getBoolean("keep-cave-torches", false) ? Rules.Builds.ALL : Rules.Builds.CLEAR,
            Math.clamp(getConfig().getInt("placed-blocks-buffer-chunks", 1), 0, 32),
            getConfig().getBoolean("keep-entities", true) ? Rules.Entities.ALL : Rules.Entities.NONE);
        if (level != null) rules = Rules.of(level);
        else if (!getConfig().contains("keep-cave-torches", true)) rules = rules.fromOldConfig();
        Path backups = server.resolve(getConfig().getString("backup-folder", "update-backups")).normalize();
        if (server.startsWith(backups)) throw new IOException("backup-folder cannot contain the server folder");
        Files.createDirectories(backups);
        if (!Files.isWritable(backups)) throw new IOException("cannot write to " + backups);

        to.sendMessage("Level " + rules.describe());
        to.sendMessage("Scanning chunks, this can take a few minutes...");
        List<KeepList.Area> areas = KeepList.load(keepFile());
        double[][] centers = Stream.concat(spots.stream().map(s -> new double[] {s.x(), s.z()}),
            areas.stream().map(a -> new double[] {a.x(), a.z(), a.radius()})).toArray(double[][]::new);
        Chunks.Dimension dim = Chunks.findOverworld(world);
        int threads = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4);   // leave cores for the players
        long started = System.nanoTime();
        Map<Long, PreviewMap.Kind> kept;
        try (ScanProgress progress = to instanceof Player ? ScanProgress.bar(to) : ScanProgress.lines(to::sendMessage, 5000)) {
            kept = Chunks.findProtected(dim, world, centers, radius, rules, threads, progress, to::sendMessage);
        }
        PreviewMap map = new PreviewMap();
        double[][] chosen = Arrays.copyOf(centers, spots.size());
        Map<PreviewMap.Kind, Integer> counts = new EnumMap<>(PreviewMap.Kind.class);
        long[] n = Chunks.trim(dim, centers, radius, kept, false, (cx, cz, removed) -> {
            PreviewMap.Kind kind = removed ? PreviewMap.Kind.REMOVED : Chunks.inside(cx, cz, chosen, radius) ? PreviewMap.Kind.NEAR
                : kept.getOrDefault(Chunks.key(cx, cz), PreviewMap.Kind.LISTED);
            map.add(cx, cz, kind);
            counts.merge(kind, 1, Integer::sum);
        });
        to.sendMessage(String.format(Locale.ROOT, "Scan finished in %.1f seconds.", (System.nanoTime() - started) / 1e9));
        to.sendMessage(String.format(Locale.ROOT, "Keeping %.0f blocks around:", radius));
        spots.forEach(s -> to.sendMessage("  " + s.x() + ", " + s.z() + " (" + s.source() + ")"));
        areas.forEach(a -> to.sendMessage("  " + a + " from your keep list"));
        to.sendMessage("About " + n[0] + " overworld chunks would be removed and generated again, " + n[1] + " stay. Chunks not saved to disk yet are not counted.");
        counts.remove(PreviewMap.Kind.REMOVED);
        if (!counts.isEmpty()) to.sendMessage("Why they stay, in chunks:");
        counts.forEach((kind, count) -> to.sendMessage("  " + kind.label.substring("KEPT: ".length()).toLowerCase(Locale.ROOT) + ": " + count));
        List<long[]> farAreas = Chunks.farAreas(kept.keySet(), centers, radius);
        if (!farAreas.isEmpty()) {
            to.sendMessage(farAreas.size() + " areas outside the radius stay. Largest:");
            farAreas.stream().limit(8).forEach(a -> to.sendMessage("  around " + a[1] + ", " + a[2] + " (" + a[0] + " chunks)"));
        }

        Path picture = getDataPath().resolve("preview-map.png");
        try {
            map.save(picture);
            to.sendMessage("Map: " + picture + " (red is removed, the rest stays)");
        } catch (IOException e) {
            to.sendMessage("The map could not be saved: " + e.getMessage());   // the update does not need it
        }

        PaperBuild build = null;
        String jar = "";
        if (getConfig().getBoolean("update-paper", true)) {
            String target = getConfig().getString("target-version", "");
            if (!target.matches("\\d+(\\.\\d+)+")) throw new IOException("target-version in config.yml must look like 26.4.1");
            if (compareVersions(target, getServer().getMinecraftVersion()) < 0)
                throw new IOException("a world cannot go back from " + getServer().getMinecraftVersion() + " to " + target);
            jar = runningJar(server);
            build = PaperBuild.newest(target, userAgent());
            to.sendMessage(build.label() + " would replace " + jar + ".");
            if (!build.stable() && !getConfig().getBoolean("allow-unstable", false))
                throw new IOException("Paper " + target + " has no STABLE build yet. Wait, or set allow-unstable to true in config.yml.");
            to.sendMessage("Plugins are not updated. Check these for " + target + " support: " + String.join(", ",
                Arrays.stream(getServer().getPluginManager().getPlugins()).filter(p -> p != this).map(Plugin::getName).toList()));
        }
        to.sendMessage("Backup: " + PendingUpdate.gigabytes(PendingUpdate.folderSize(server, backups)) + " to " + backups);
        prepared = new Prepared(new Plan(world, centers, radius, rules, backups, jar, "", "",
            build == null ? "" : build.label(), ""), build);
        to.sendMessage("Something red that should stay? Stand there, run /chunkrefresh keep 200 and preview again.");
        to.sendMessage("Too much or too little stays? Try another level: /chunkrefresh preview " + String.join(" | ", Rules.LEVELS));
        to.sendMessage("Nothing has changed yet. To go ahead: /chunkrefresh confirm");
    }

    private void confirm(CommandSender to) throws IOException, InterruptedException {
        Prepared p = prepared;
        if (p == null) { to.sendMessage("Run /chunkrefresh preview first."); return; }
        Plan plan = p.plan;
        if (p.build != null) {
            String name = "paper-" + p.build.version() + "-" + p.build.id() + ".jar";
            to.sendMessage("Downloading " + p.build.label() + "...");
            p.build.download(getDataPath().resolve(name), userAgent());
            plan = new Plan(plan.world(), plan.centers(), plan.radius(), plan.rules(), plan.backups(),
                plan.jar(), name, p.build.sha256(), plan.label(), "");
        }
        plan.save(Plan.file(getDataPath()));
        prepared = null;
        to.sendMessage("Ready. Restart the server when it suits you. The next start makes the backup and removes the chunks"
            + (p.build == null ? "." : ", then stops. Start it once more to run the new version."));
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
