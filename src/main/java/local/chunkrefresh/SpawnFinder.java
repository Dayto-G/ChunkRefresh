package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Finds spawns that other plugins keep in their own YAML files, since not every plugin moves the world spawn.
 * It looks for x and z stored under a name such as "spawn", or in a file with such a name.
 */
record SpawnFinder(String worldName, String worldId) {
    record Spot(int x, int z, String source) {
        static Spot parse(String text, String source) {
            String[] p = text.split(",");
            try {
                if (p.length == 2) return new Spot(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), source);
            } catch (NumberFormatException ignored) {
                // Reported below.
            }
            throw new IllegalArgumentException("Coordinates must be whole numbers, x then z. Got: " + text);
        }
    }

    private static final Pattern SPAWN = Pattern.compile("(set|first|main|server|world|global|default|new)?[-_]?spawns?[-_]?(point|location|loc|pos)?");
    private static final int MOST = 20;

    List<Spot> find(Path plugins, Set<String> skip) throws IOException {
        List<Spot> found = new ArrayList<>();
        List<Path> folders;
        try (Stream<Path> s = Files.list(plugins)) {
            folders = s.filter(Files::isDirectory).filter(p -> !skip.contains(p.getFileName().toString())).sorted().toList();
        }
        for (Path folder : folders) {
            List<Path> files;
            try (Stream<Path> s = Files.list(folder)) {
                files = s.filter(p -> p.toString().endsWith(".yml") || p.toString().endsWith(".yaml")).sorted().toList();
            } catch (IOException e) {
                continue;   // not readable by the server, so nothing to learn from it
            }
            for (Path file : files) {
                YamlConfiguration yaml = new YamlConfiguration();
                try {
                    if (Files.size(file) > 1_000_000) continue;
                    yaml.load(file.toFile());
                } catch (IOException | InvalidConfigurationException | RuntimeException e) {
                    continue;
                }
                String name = file.getFileName().toString().replaceFirst("\\.ya?ml$", "");
                search(yaml, isSpawn(name), null, folder.getFileName() + "/" + file.getFileName(), found);
            }
        }
        List<Spot> unique = new ArrayList<>();
        for (Spot s : found) if (unique.stream().noneMatch(u -> u.x == s.x && u.z == s.z)) unique.add(s);
        if (unique.size() > MOST)
            throw new IOException("found " + unique.size()
                + " possible spawns in plugin files. Give the center yourself: /chunkrefresh preview <radius> <x> <z>");
        return unique;
    }

    private static boolean isSpawn(String name) { return SPAWN.matcher(name.toLowerCase(Locale.ROOT)).matches(); }

    private void search(ConfigurationSection at, boolean spawn, String world, String source, List<Spot> out) {
        for (String key : List.of("world-name", "world", "worldName"))
            if (at.isString(key)) { world = at.getString(key); break; }
        if (spawn && isNumber(at, "x") && isNumber(at, "z") && here(world))
            out.add(new Spot((int) Math.floor(at.getDouble("x")), (int) Math.floor(at.getDouble("z")), source));
        for (String key : at.getKeys(false)) {
            boolean s = spawn || isSpawn(key);
            // Plugins that keep one spawn per world often use the world as the key.
            boolean otherWorld = Bukkit.getServer() != null && Bukkit.getWorld(key) != null;
            String w = key.equals(worldName) || key.equals(worldId) || otherWorld ? key : world;
            if (at.get(key) instanceof Location l) {
                if (s && here(l.getWorld() == null ? w : l.getWorld().getName())) out.add(new Spot(l.getBlockX(), l.getBlockZ(), source));
            } else if (at.isConfigurationSection(key)) {
                search(at.getConfigurationSection(key), s, w, source, out);
            }
        }
    }

    private static boolean isNumber(ConfigurationSection at, String key) { return at.isInt(key) || at.isDouble(key) || at.isLong(key); }

    private boolean here(String world) {
        return world == null || world.equals(worldName) || world.equals(worldId) || world.equals("minecraft:overworld");
    }
}
