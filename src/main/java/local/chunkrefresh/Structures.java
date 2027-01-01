package local.chunkrefresh;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** The structures that the game generated, such as villages and mineshafts, by the boxes it saves. Safe to use from several threads. */
final class Structures {
    /** Structures deep underground. A road above one is not part of it, so their height counts too. */
    private static final Pattern UNDERGROUND = Pattern.compile(".*(mineshaft|stronghold|trial_chambers|ancient_city).*");
    /**
     * Caves often run through these. The game puts no torches in them, or in a mineshaft so few (at most 23 in 3 by 3 chunks
     * in the worlds that were tried) that they do not make a lit cave.
     */
    private static final Pattern FEW_TORCHES = Pattern.compile(".*(mineshaft|trial_chambers|ancient_city).*");
    private static final Pattern NO_TORCHES = Pattern.compile("trial_chambers|ancient_city|desert_pyramid|jungle_pyramid|monument|ocean_ruin.*"
        + "|shipwreck.*|ruined_portal.*|trail_ruins|swamp_hut|buried_treasure");
    /** Mineshaft supports reach below the saved box. */
    private static final int SUPPORT_DEPTH = 24;

    /** The blocks of players that the game also puts in these structures. Only names seen there, so that bases next to them still count. */
    private static final Map<String, Pattern> GENERATED = Map.of(
        "mineshaft", Pattern.compile("minecraft:((dark_)?oak_(planks|fence)|rail|(wall_)?torch|cobblestone)"),
        "stronghold", Pattern.compile("minecraft:((wall_)?torch|bookshelf|cobblestone(_stairs)?|iron_(bars|door)|ladder|oak_(door|fence|planks)"
            + "|smooth_stone_slab|stone_brick_(slab|stairs)|stone_bricks|stone_button)"),
        "ancient_city", Pattern.compile("minecraft:(.*_(carpet|wool)|campfire|(.*_)?candle|.*deepslate.*_(slab|stairs)|cobblestone|comparator"
            + "|dark_oak_(fence|planks)|glass(_pane)?|iron_trapdoor|ladder|lectern|lever|redstone_(lamp|wire|(wall_)?torch)|repeater|soul_lantern"
            + "|sticky_piston|stone_pressure_plate|(wall_)?torch)"),
        "trial_chambers", Pattern.compile("minecraft:(barrel|.*_(bed|stained_glass)|(.*_)?candle|cobblestone|crafting_table|dispenser|hopper|ladder"
            + "|oak_(button|fence|pressure_plate|slab)|.*copper_(door|trapdoor|slab|stairs)|polished_tuff_slab|(red|white)_concrete"
            + "|red_glazed_terracotta|stone_bricks|stone_button)"));

    /** @param pieces the boxes as the game saves them, {x0, y0, z0, x1, y1, z1} */
    record Structure(String id, List<Box> boxes, List<int[]> pieces) {
        /** Without its first chunk, nobody knows where the rest of it is. Then only blocks that the game does not put there count as placed. */
        static Structure gone(String id) { return new Structure(id, List.of(), List.of()); }

        /** Whether a block can be a hidden rest of this structure. The map must not give those away. */
        boolean canHide(String block) {
            return pieces.isEmpty() && GENERATED.entrySet().stream().anyMatch(g -> id.contains(g.getKey()) && g.getValue().matcher(block).matches());
        }

        /** The same for an entity. */
        private boolean canHideEntity(String entity) {
            return pieces.isEmpty() && id.contains("mineshaft") && entity.equals("minecraft:chest_minecart");
        }

        boolean has(int x, int y, int z) {
            int off = UNDERGROUND.matcher(id).matches() ? 1 : 16;   // what is on the surface follows the terrain
            return pieces.stream().anyMatch(b -> x >= b[0] - 1 && x <= b[3] + 1 && y >= b[1] - off && y <= b[4] + off
                && z >= b[2] - 1 && z <= b[5] + 1);
        }

        /** The most torches for each piece that the game makes, with some room above what 500 structures had. */
        double ownTorches() {
            String kind = id.substring(id.indexOf(':') + 1);
            if (NO_TORCHES.matcher(kind).matches()) return 0;
            return kind.startsWith("mineshaft") ? 0.25 : kind.equals("stronghold") || kind.equals("mansion") ? 0.4 : 1;
        }

        private Set<Long> chunks() {
            Set<Long> out = new HashSet<>();
            for (int[] b : pieces)
                for (int x = b[0] >> 4; x <= b[3] >> 4; x++) for (int z = b[2] >> 4; z <= b[5] >> 4; z++) out.add(Chunks.key(x, z));
            return out;
        }
    }

    /** @param torchesFrom the height from which torches in it can be from the game. There can be a lit cave below */
    record Box(int x0, int y0, int z0, int x1, int y1, int z1, int torchesFrom) {
        boolean has(int x, int y, int z) { return x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1; }

        boolean hasTorches(int x, int y, int z) { return y >= torchesFrom && has(x, y, z); }
    }

    private final Path regions;
    private final Map<String, Structure> known = new ConcurrentHashMap<>();

    Structures(Path regions) { this.regions = regions; }

    /** The structures that reach into a chunk, each with a key of its own. */
    Map<String, Structure> around(Map<String, Object> chunk) {
        Map<String, Structure> out = new HashMap<>();
        if (chunk.get("structures") instanceof Map<?, ?> s && s.get("References") instanceof Map<?, ?> references)
            references.forEach((id, starts) -> {
                if (!(starts instanceof long[] list)) return;
                for (long at : list) out.put(id + "@" + at, known.computeIfAbsent(id + "@" + at, k -> load(id.toString(), at)));
            });
        return out;
    }

    /**
     * The chunks of a structure if players clearly explored it, or none.
     *
     * @param torches how many torches there are in all of it
     */
    Set<Long> explored(String key, int torches) {
        Structure s = known.getOrDefault(key, Structure.gone(""));
        Set<Long> chunks = s.chunks();
        return torches >= s.ownTorches() * s.pieces.size() + Math.clamp(chunks.size() * 2L, 8, 25) ? chunks : Set.of();
    }

    /** Whether an entity at this position is, or can be, from a generated structure. */
    boolean canHaveMade(String entity, int cx, int cz, int x, int y, int z) {
        try {
            Map<String, Object> chunk = read(cx, cz);
            // Saved before Minecraft 1.18, so nobody can tell. Those that players visited stay anyway, and the rest holds nothing of theirs.
            if (chunk != null && chunk.containsKey("Level")) return true;
            return chunk != null && around(chunk).values().stream()
                .anyMatch(s -> s.boxes.stream().anyMatch(b -> b.has(x, y, z)) || s.canHideEntity(entity));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** What a chunk says about structures, or null if there is no such chunk. */
    private Map<String, Object> read(int cx, int cz) throws IOException {
        Path file = regions.resolve("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        if (!Files.exists(file)) return null;
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            f.seek(((cz & 31) * 32 + (cx & 31)) * 4L);
            int location = f.readInt();
            return location == 0 ? null : Chunks.readChunk(f, location, regions, cx, cz, Set.of("structures", "Level"));
        }
    }

    /** One structure, read from the chunk it starts in. The game saves that the other way around: z is in the high half. */
    private Structure load(String id, long firstChunk) {
        try {
            Map<String, Object> chunk = read((int) firstChunk, (int) (firstChunk >> 32));
            if (chunk == null || !(chunk.get("structures") instanceof Map<?, ?> s && s.get("starts") instanceof Map<?, ?> starts
                && starts.get(id) instanceof Map<?, ?> start && start.get("Children") instanceof List<?> children)) return Structure.gone(id);
            List<int[]> pieces = new ArrayList<>();
            for (Object child : children) if (child instanceof Map<?, ?> c && c.get("BB") instanceof int[] b && b.length == 6) pieces.add(b);
            return new Structure(id, pieces.stream().map(b -> box(id, b)).toList(), pieces);
        } catch (IOException | RuntimeException e) {
            return Structure.gone(id);
        }
    }

    /** Buildings on the surface follow the terrain, which the saved height does not always show. */
    private static Box box(String id, int[] b) {
        boolean deep = UNDERGROUND.matcher(id).matches();
        return new Box(b[0] - 1, deep ? b[1] - SUPPORT_DEPTH : Integer.MIN_VALUE, b[2] - 1, b[3] + 1, deep ? b[4] + 1 : Integer.MAX_VALUE, b[5] + 1,
            FEW_TORCHES.matcher(id).matches() ? Integer.MAX_VALUE : b[1] - SUPPORT_DEPTH);
    }
}
