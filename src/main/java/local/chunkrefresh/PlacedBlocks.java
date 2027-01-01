package local.chunkrefresh;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import local.chunkrefresh.Structures.Structure;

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
        "chest", "trapped_chest", "ender_chest", "shulker_box");
    private static final Pattern PLACED_ENDING = Pattern.compile(".*(torch|lantern|rail|_planks|_stairs|_slab|_fence|_fence_gate|_door|_trapdoor"
        + "|_button|_pressure_plate|_sign|_bed|_wool|_carpet|_concrete|_concrete_powder|_stained_glass|_glass_pane|glass_pane"
        + "|_glazed_terracotta|_banner|candle|_shulker_box|_copper_chest|copper_chest)");
    /** Only there if a player lit or opened it, wherever it is. Ruined portals generate unlit. */
    private static final Set<String> PORTALS = Set.of("minecraft:nether_portal", "minecraft:end_portal");
    private static final String MOSSY = "minecraft:mossy_cobblestone";
    /** Below this, flowing water and lava also make cobblestone. */
    private static final int COBBLESTONE_FROM_Y = 60;
    /** What people leave behind while exploring. With {@link Rules.Builds#CLEAR} these only count in the open. */
    private static final Pattern LEFT_BEHIND = Pattern.compile("minecraft:(.*torch|cobblestone|ladder|scaffolding|crafting_table|furnace)");
    /** Fewer of those than this in a chunk is not a build by itself, but can be part of a road. */
    private static final int FEW = 4;
    /** Chests that also generate. Until someone opens those, they carry a loot table. */
    private static final Pattern CHEST = Pattern.compile("minecraft:(trapped_|.*copper_)?chest");
    enum Found { NOTHING, FEW, PLACED, PORTAL }

    /**
     * What is in a chunk.
     *
     * @param caveTorches  the number of torches that players left under the ground
     * @param stairs       whether those light a stairway that someone dug
     * @param inStructures the number of torches in each generated structure, also those of the game itself
     */
    record Look(Found found, int caveTorches, LitCaves.Stairs stairs, Map<String, Integer> inStructures) {}

    private static final Pattern TORCH = Pattern.compile("minecraft:(.*_)?torch");
    /** What someone can walk through on a stairway. */
    private static final Pattern WALK_THROUGH = Pattern.compile("minecraft:(air|cave_air|(.*_)?torch|glow_lichen|cave_vines.*|cobweb|(.*_)?rail"
        + "|(.*_)?button|(.*_)?sign|ladder)");

    /** What a chunk must have been read with to look at it. */
    static final Set<String> TAGS = Set.of("sections", "structures", "block_entities", "Heightmaps", "yPos");

    private final Structures structures;
    private final Map<String, Boolean> known = new ConcurrentHashMap<>();

    PlacedBlocks(Structures structures) { this.structures = structures; }

    static boolean isTorch(String name) { return TORCH.matcher(name).matches(); }

    static boolean isPortal(String name) { return PORTALS.contains(name); }

    /** Whether a block with this name hints at a player. */
    static boolean isTypical(String name) {
        String n = name.startsWith("minecraft:") ? name.substring(10) : name;
        return PLACED.contains(n) || isPortal(name) || PLACED_ENDING.matcher(n).matches() && !NATURAL.contains(n);
    }

    /**
     * Looks at the exact position of every typical block. With NONE or PORTALS, or if no player has been in the chunk, only portals count.
     * The chunk must have been read with {@link #TAGS}.
     */
    Look look(Map<String, Object> chunk, int cx, int cz, boolean visited, Rules.Builds builds) {
        return new Search(chunk, visited && (builds == Rules.Builds.CLEAR || builds == Rules.Builds.ALL), builds == Rules.Builds.CLEAR).run(cx, cz);
    }

    /** One look at one chunk, block by block. */
    private final class Search {
        private final Map<String, Object> chunk;
        private final ChunkBlocks blocks;
        private final boolean onlyPortals, onlyClear, hasMoss;
        /** The structures around it. Reading those takes time, so only once there is a typical block. */
        private Map<String, Structure> around;

        private boolean portal, placed;
        private int few, caveTorches;
        private final Map<String, Integer> inStructures = new HashMap<>();
        /** Those under the ground and outside structures, as {x, y, z} with x and z in the chunk. Mineshafts have stairs of their own. */
        private final List<int[]> torches = new ArrayList<>();

        Search(Map<String, Object> chunk, boolean allBlocks, boolean onlyClear) {
            this.chunk = chunk;
            this.onlyPortals = !allBlocks;
            this.onlyClear = onlyClear;
            blocks = new ChunkBlocks(chunk);
            hasMoss = blocks.contains(MOSSY);
        }

        Look run(int cx, int cz) {
            for (ChunkBlocks.Section s : blocks.sections())
                s.each(name -> known.computeIfAbsent(name, PlacedBlocks::isTypical),
                    i -> typicalBlock(s.name(i), cx * 16 + (i & 15), s.bottom() + (i >> 8), cz * 16 + (i >> 4 & 15)));
            Found found = portal ? Found.PORTAL : placed ? Found.PLACED : few > 0 ? Found.FEW : Found.NOTHING;
            return new Look(found, caveTorches, torches.isEmpty() ? LitCaves.Stairs.NONE : tunnels(blocks).stairs(torches), inStructures);
        }

        private void typicalBlock(String block, int x, int y, int z) {
            portal |= isPortal(block);
            if (onlyPortals) return;
            if (around == null) around = structures.around(chunk);
            if (isTorch(block)) countTorch(x, y, z);
            if (placed || canBeGenerated(block, x, y, z)) return;
            boolean leftBehind = onlyClear && LEFT_BEHIND.matcher(block).matches();
            if (leftBehind && blocks.isCovered(x, y, z)) return;
            placed = !leftBehind || ++few >= FEW;
        }

        private void countTorch(int x, int y, int z) {
            // Where two structures meet, it can be from the one that has torches of its own.
            around.entrySet().stream().filter(e -> e.getValue().has(x, y, z)).max(Comparator.comparingDouble(e -> e.getValue().ownTorches()))
                .ifPresent(e -> inStructures.merge(e.getKey(), 1, Integer::sum));
            if (!blocks.isCovered(x, y, z)) return;
            if (!inBox(b -> b.hasTorches(x, y, z))) caveTorches++;
            if (!inBox(b -> b.has(x, y, z))) torches.add(new int[] {x & 15, y, z & 15});
        }

        /** Whether the game itself may have put the block here. */
        private boolean canBeGenerated(String block, int x, int y, int z) {
            return block.equals("minecraft:cobblestone") && (y < COBBLESTONE_FROM_Y || isInDungeon(x, y, z))
                || block.endsWith("chest") && CHEST.matcher(block).matches() && isGeneratedChest(x, y, z)
                || around.values().stream().anyMatch(s -> s.canHide(block)) && blocks.isCovered(x, y, z)
                || inBox(b -> b.has(x, y, z));
        }

        private boolean inBox(Predicate<Structures.Box> wanted) {
            return around.values().stream().anyMatch(s -> s.boxes().stream().anyMatch(wanted));
        }

        /** An unopened chest with loot, or a dungeon chest: dungeons are not saved as structures, but have a floor of (mossy) cobblestone. */
        private boolean isGeneratedChest(int x, int y, int z) {
            if (chunk.get("block_entities") instanceof List<?> list)
                for (Object o : list)
                    if (o instanceof Map<?, ?> e && e.containsKey("LootTable") && Integer.valueOf(x).equals(e.get("x"))
                        && Integer.valueOf(y).equals(e.get("y")) && Integer.valueOf(z).equals(e.get("z"))) return true;
            if (y >= COBBLESTONE_FROM_Y && !isInDungeon(x, y, z)) return false;   // the floor of a house
            String floor = blocks.at(x, y - 1, z);
            return floor.equals("minecraft:cobblestone") || floor.equals(MOSSY);
        }

        /** Most of the floor of a dungeon is mossy, also under its walls. Those are up to 5 blocks high. */
        private boolean isInDungeon(int x, int y, int z) {
            if (!hasMoss) return false;
            for (int i = Math.max(0, (x & 15) - 1); i <= Math.min(15, (x & 15) + 1); i++)
                for (int k = Math.max(0, (z & 15) - 1); k <= Math.min(15, (z & 15) + 1); k++)
                    for (int down = 0; down <= 5; down++) if (blocks.at(i, y - down, k).equals(MOSSY)) return true;
            return false;
        }
    }

    /** The same blocks, as far as stairways are concerned. */
    private static LitCaves.Blocks tunnels(ChunkBlocks blocks) {
        LitCaves.Blocks out = new LitCaves.Blocks(blocks.cover());
        for (ChunkBlocks.Section s : blocks.sections()) {
            byte[] kinds = new byte[4096];   // solid, unless found otherwise
            s.each(PlacedBlocks::isFluid, i -> kinds[i] = LitCaves.FLUID);
            s.each(name -> WALK_THROUGH.matcher(name).matches(), i -> kinds[i] = LitCaves.OPEN);
            out.add(s.y(), kinds);
        }
        return out;
    }

    private static boolean isFluid(String name) { return name.equals("minecraft:water") || name.equals("minecraft:lava"); }
}
