package local.chunkrefresh;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Tells whether players built something in a chunk. Minecraft does not record who placed a block, so this looks for
 * blocks that terrain never contains (torches, rails, planks...) and leaves out those inside a generated structure
 * such as a village or mineshaft, using the structure boxes the game saves. Safe to use from several threads.
 */
final class PlacedBlocks {
    /** Generation makes these outside structures too: moss carpets on the ground, sandstone slabs in desert wells. */
    private static final Set<String> NATURAL = Set.of("moss_carpet", "pale_moss_carpet", "sandstone_slab");
    private static final Set<String> PLACED = Set.of("dirt_path", "ladder", "scaffolding", "crafting_table", "furnace", "blast_furnace",
        "smoker", "barrel", "hopper", "dropper", "dispenser", "piston", "sticky_piston", "observer", "repeater", "comparator",
        "redstone_wire", "lever", "redstone_lamp", "glass", "tinted_glass", "bricks", "smooth_stone", "stone_bricks", "bookshelf",
        "campfire", "soul_campfire", "farmland", "enchanting_table", "anvil", "beacon", "iron_bars", "composter", "lectern", "cobblestone",
        "chest", "trapped_chest", "ender_chest");
    private static final Pattern PLACED_ENDING = Pattern.compile(".*(torch|lantern|rail|_planks|_stairs|_slab|_fence|_fence_gate|_door|_trapdoor"
        + "|_button|_pressure_plate|_sign|_bed|_wool|_carpet|_concrete|_concrete_powder|_stained_glass|_glass_pane|glass_pane"
        + "|_glazed_terracotta|_banner|candle|_shulker_box|_copper_chest|copper_chest)");
    /** Only there if a player lit or opened it, wherever it is. Ruined portals generate unlit. */
    private static final Set<String> PORTALS = Set.of("minecraft:nether_portal", "minecraft:end_portal");
    /** Below this, flowing water and lava also make cobblestone. */
    private static final int COBBLESTONE_FROM_Y = 60;
    /** What people leave behind while exploring. With {@link Rules.Builds#CLEAR} these only count in the open. */
    private static final Pattern LEFT_BEHIND = Pattern.compile("minecraft:(.*torch|cobblestone|ladder|scaffolding|crafting_table|furnace)");
    /** Fewer of those than this in a chunk is not a build by itself, but can be part of a road. */
    private static final int FEW = 4;
    /** Chests that also generate. Until someone opens those, they carry a loot table. */
    private static final Pattern CHEST = Pattern.compile("minecraft:(trapped_|.*copper_)?chest");
    /** What counts as cover if the game did not save a height map. Not complete: when in doubt a block is in the open, and stays. */
    private static final Pattern GROUND = Pattern.compile("minecraft:((smooth_|end_)?stone|(cobbled_)?deepslate|granite|diorite|andesite|tuff|calcite|(smooth_)?basalt"
        + "|dirt|coarse_dirt|rooted_dirt|grass_block|podzol|mycelium|mud|clay|gravel|(red_)?sand|(red_)?sandstone|(.*_)?terracotta|.*_ore|snow_block|(.*_)?ice"
        + "|moss_block|dripstone_block|water|lava|.*_log)");
    /** Structures deep underground. A road above one is not part of it, so their height counts too. */
    private static final Pattern UNDERGROUND = Pattern.compile(".*(mineshaft|stronghold|trial_chambers|ancient_city).*");
    /** Mineshaft supports reach below the saved box. */
    private static final int SUPPORT_DEPTH = 24;

    enum Found { NOTHING, FEW, PLACED, PORTAL }

    private record Box(int x0, int y0, int z0, int x1, int y1, int z1) {
        boolean has(int x, int y, int z) { return x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1; }
    }

    static final Set<String> TAGS = Set.of("sections", "structures", "block_entities", "Heightmaps", "yPos");

    private final Path regions;
    private final Map<String, Boolean> known = new ConcurrentHashMap<>();
    private final Map<String, List<Box>> structures = new ConcurrentHashMap<>();

    PlacedBlocks(Path regions) { this.regions = regions; }

    /** Whether a block with this name hints at a player. */
    static boolean isPortal(String name) { return PORTALS.contains(name); }

    static boolean isTypical(String name) {
        String n = name.startsWith("minecraft:") ? name.substring(10) : name;
        return PLACED.contains(n) || PORTALS.contains(name) || PLACED_ENDING.matcher(n).matches() && !NATURAL.contains(n);
    }

    /**
     * Looks at the exact position of every typical block. With NONE or PORTALS, or if no player has been in the chunk, only portals count.
     * The chunk must have been read with {@link #TAGS}.
     */
    Found inChunk(Map<String, Object> chunk, int cx, int cz, boolean visited, Rules.Builds builds) {
        boolean lookForBlocks = visited && (builds == Rules.Builds.CLEAR || builds == Rules.Builds.ALL);
        int few = 0;
        if (!(chunk.get("sections") instanceof List<?> sections)) return Found.NOTHING;
        List<Box> boxes = null;
        int[] cover = null;
        boolean placed = false;   // keep looking, a portal matters more
        boolean dungeon = sections.stream().anyMatch(s -> palette(s).stream().anyMatch(b -> name(b).equals("minecraft:mossy_cobblestone")));
        for (Object s : sections) {
            List<?> palette = palette(s);
            boolean[] typical = new boolean[palette.size()];
            boolean any = false;
            for (int i = 0; i < typical.length; i++) any |= typical[i] = known.computeIfAbsent(name(palette.get(i)), PlacedBlocks::isTypical);
            if (!any) continue;
            if (boxes == null) boxes = boxesAround(chunk);
            Map<?, ?> section = (Map<?, ?>) s;
            int bottom = ((Number) section.get("Y")).intValue() * 16;
            long[] data = ((Map<?, ?>) section.get("block_states")).get("data") instanceof long[] d ? d : null;
            for (int i = 0; i < 4096; i++) {
                int id = data == null ? 0 : paletteIndex(data, typical.length, i);
                if (!typical[id]) continue;
                int x = cx * 16 + (i & 15), y = bottom + (i >> 8), z = cz * 16 + (i >> 4 & 15);
                String block = name(palette.get(id));
                if (PORTALS.contains(block)) return Found.PORTAL;
                if (!lookForBlocks || placed) continue;
                if (block.equals("minecraft:cobblestone") && (dungeon || y < COBBLESTONE_FROM_Y)) continue;
                if (block.endsWith("chest") && CHEST.matcher(block).matches() && isGeneratedChest(chunk, sections, x, y, z)) continue;
                boolean leftBehind = builds == Rules.Builds.CLEAR && LEFT_BEHIND.matcher(block).matches();
                if (leftBehind) {
                    if (cover == null) cover = cover(chunk, sections);
                    if (cover[(z & 15) << 4 | x & 15] > y) continue;
                }
                if (boxes.stream().noneMatch(b -> b.has(x, y, z))) placed = !leftBehind || ++few >= FEW;
            }
        }
        return placed ? Found.PLACED : few > 0 ? Found.FEW : Found.NOTHING;
    }

    /** Whether a position in the chunk is part of a generated structure. */
    boolean insideStructure(int cx, int cz, int x, int y, int z) {
        Path file = regions.resolve("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        if (!Files.exists(file)) return false;
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            int location = location(f, cx, cz);
            return location != 0 && boxesAround(Chunks.readChunk(f, location, regions, cx, cz, Set.of("structures")))
                .stream().anyMatch(b -> b.has(x, y, z));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static int location(RandomAccessFile f, int cx, int cz) throws IOException {
        f.seek(((cz & 31) * 32 + (cx & 31)) * 4L);
        return f.readInt();
    }

    /**
     * The highest block other than leaves in each column, by the height map that the game saves. Old chunks that a newer
     * version has only loaded in part lack that map, so then this looks at the blocks.
     */
    static int[] cover(Map<String, Object> chunk, List<?> sections) {
        int[] top = new int[256];
        if (chunk.get("Heightmaps") instanceof Map<?, ?> maps && maps.get("MOTION_BLOCKING_NO_LEAVES") instanceof long[] heights
            && heights.length == 37 && chunk.get("yPos") instanceof Number lowest) {
            for (int i = 0; i < 256; i++) top[i] = lowest.intValue() * 16 + (int) (heights[i / 7] >>> i % 7 * 9 & 511) - 1;
            return top;
        }
        java.util.Arrays.fill(top, Integer.MIN_VALUE);
        for (Object s : sections) {
            List<?> palette = palette(s);
            boolean[] ground = new boolean[palette.size()];
            boolean any = false;
            for (int i = 0; i < ground.length; i++) any |= ground[i] = GROUND.matcher(name(palette.get(i))).matches();
            if (!any) continue;
            Map<?, ?> section = (Map<?, ?>) s;
            int bottom = ((Number) section.get("Y")).intValue() * 16;
            long[] data = ((Map<?, ?>) section.get("block_states")).get("data") instanceof long[] d ? d : null;
            for (int i = 0; i < 4096; i++)
                if (ground[data == null ? 0 : paletteIndex(data, ground.length, i)]) top[i & 255] = Math.max(top[i & 255], bottom + (i >> 8));
        }
        return top;
    }

    /** An unopened chest with loot, or a dungeon chest: dungeons are not saved as structures, but have a cobblestone floor. */
    private static boolean isGeneratedChest(Map<String, Object> chunk, List<?> sections, int x, int y, int z) {
        if (chunk.get("block_entities") instanceof List<?> list)
            for (Object o : list)
                if (o instanceof Map<?, ?> e && e.containsKey("LootTable") && Integer.valueOf(x).equals(e.get("x"))
                    && Integer.valueOf(y).equals(e.get("y")) && Integer.valueOf(z).equals(e.get("z"))) return true;
        String floor = blockAt(sections, x, y - 1, z);
        return floor.equals("minecraft:cobblestone") || floor.equals("minecraft:mossy_cobblestone");
    }

    private static String blockAt(List<?> sections, int x, int y, int z) {
        for (Object s : sections) {
            List<?> palette = palette(s);
            if (palette.isEmpty() || ((Number) ((Map<?, ?>) s).get("Y")).intValue() != y >> 4) continue;
            return name(palette.get(((Map<?, ?>) ((Map<?, ?>) s).get("block_states")).get("data") instanceof long[] data
                ? paletteIndex(data, palette.size(), (y & 15) << 8 | (z & 15) << 4 | x & 15) : 0));
        }
        return "";
    }

    private static int paletteIndex(long[] data, int paletteSize, int block) {
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(paletteSize - 1)), perLong = 64 / bits;
        return (int) (data[block / perLong] >>> block % perLong * bits) & (1 << bits) - 1;
    }

    private static List<?> palette(Object section) {
        return section instanceof Map<?, ?> m && m.get("block_states") instanceof Map<?, ?> b && b.get("palette") instanceof List<?> l ? l : List.of();
    }

    /** A palette entry is a name, or a compound with the name under "Name", "id" (newer) or "" (a name in a mixed list). */
    private static String name(Object entry) {
        if (entry instanceof Map<?, ?> m)
            for (String key : List.of("Name", "id", "")) if (m.get(key) instanceof String s) return s;
        return entry instanceof String s ? s : "";
    }

    private List<Box> boxesAround(Map<String, Object> chunk) {
        List<Box> out = new ArrayList<>();
        if (chunk.get("structures") instanceof Map<?, ?> s && s.get("References") instanceof Map<?, ?> references)
            references.forEach((id, starts) -> {
                if (starts instanceof long[] list)
                    for (long at : list) out.addAll(structures.computeIfAbsent(id + "@" + at, k -> load(id.toString(), (int) at, (int) (at >> 32))));
            });
        return out;
    }

    /** The boxes of one structure, read from the chunk it starts in. Empty if that chunk is gone, so its blocks count as placed. */
    private List<Box> load(String id, int cx, int cz) {
        Path file = regions.resolve("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        if (!Files.exists(file)) return List.of();
        List<Box> out = new ArrayList<>();
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            int location = location(f, cx, cz);
            if (location == 0) return List.of();
            Object start = Chunks.readChunk(f, location, regions, cx, cz, Set.of("structures")).get("structures") instanceof Map<?, ?> s
                && s.get("starts") instanceof Map<?, ?> starts ? starts.get(id) : null;
            if (!(start instanceof Map<?, ?> m && m.get("Children") instanceof List<?> pieces)) return List.of();
            boolean deep = UNDERGROUND.matcher(id).matches();
            for (Object piece : pieces) {
                if (!(piece instanceof Map<?, ?> p && p.get("BB") instanceof int[] b && b.length == 6)) continue;
                // Buildings on the surface follow the terrain, which the saved height does not always show.
                out.add(new Box(b[0] - 1, deep ? b[1] - SUPPORT_DEPTH : Integer.MIN_VALUE, b[2] - 1,
                    b[3] + 1, deep ? b[4] + 1 : Integer.MAX_VALUE, b[5] + 1));
            }
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
        return out;
    }
}
