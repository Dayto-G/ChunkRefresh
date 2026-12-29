package local.chunkrefresh;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** The blocks of one saved chunk. */
final class ChunkBlocks {
    /** What counts as cover if the game did not save a height map. Not complete: when in doubt a block is in the open, and stays. */
    private static final Pattern GROUND = Pattern.compile("minecraft:((smooth_|end_)?stone|(cobbled_)?deepslate|granite|diorite|andesite|tuff|calcite"
        + "|(smooth_)?basalt|dirt|coarse_dirt|rooted_dirt|grass_block|podzol|mycelium|mud|clay|gravel|(red_)?sand|(red_)?sandstone|(.*_)?terracotta"
        + "|.*_ore|snow_block|(.*_)?ice|moss_block|dripstone_block|water|lava|.*_log)");
    /** A height map of a world of normal height: 256 numbers of 9 bits, 7 to a long. */
    private static final int HEIGHT_LONGS = 37;

    /**
     * A cube of 16 blocks. Within it, a block has the number {@code y << 8 | z << 4 | x}.
     *
     * @param y     counted in sections
     * @param names the different blocks in it
     * @param data  which of those each block is, or null if there is only one
     */
    record Section(int y, List<String> names, long[] data) {
        int bottom() { return y * 16; }

        String name(int block) { return names.get(index(block)); }

        /** The place in the names of a block. */
        private int index(int block) {
            if (data == null) return 0;
            int bits = bitsPerBlock(names.size()), perLong = 64 / bits;
            return (int) (data[block / perLong] >>> block % perLong * bits) & (1 << bits) - 1;
        }

        /** Visits the number of each block with a wanted name. */
        void each(Predicate<String> wanted, IntConsumer visitor) {
            boolean[] is = new boolean[names.size()];
            boolean any = false;
            for (int i = 0; i < is.length; i++) any |= is[i] = wanted.test(names.get(i));
            if (!any) return;
            for (int i = 0; i < 4096; i++) if (is[index(i)]) visitor.accept(i);
        }
    }

    private final Map<String, Object> chunk;
    private final List<Section> sections = new ArrayList<>();
    private int[] cover;

    /** @param chunk with its sections, Heightmaps and yPos */
    ChunkBlocks(Map<String, Object> chunk) {
        this.chunk = chunk;
        if (!(chunk.get("sections") instanceof List<?> saved)) return;
        for (Object o : saved) {
            if (!(o instanceof Map<?, ?> s && s.get("block_states") instanceof Map<?, ?> b
                && b.get("palette") instanceof List<?> palette && !palette.isEmpty())) continue;
            List<String> names = palette.stream().map(ChunkBlocks::name).toList();
            sections.add(new Section(((Number) s.get("Y")).intValue(), names, b.get("data") instanceof long[] data ? data : null));
        }
    }

    /** How many bits the game uses to save which of the names a block is. */
    static int bitsPerBlock(int names) { return Math.max(4, 32 - Integer.numberOfLeadingZeros(names - 1)); }

    /** A palette entry is a name, or a compound with the name under "Name", "id" (newer) or "" (a name in a mixed list). */
    private static String name(Object entry) {
        if (entry instanceof Map<?, ?> m)
            for (String key : List.of("Name", "id", "")) if (m.get(key) instanceof String s) return s;
        return entry instanceof String s ? s : "";
    }

    List<Section> sections() { return sections; }

    boolean contains(String name) { return sections.stream().anyMatch(s -> s.names.contains(name)); }

    /** The name of the block at a position in the world, or "" if it is not saved. */
    String at(int x, int y, int z) {
        for (Section s : sections) if (s.y == y >> 4) return s.name((y & 15) << 8 | (z & 15) << 4 | x & 15);
        return "";
    }

    boolean isCovered(int x, int y, int z) { return cover()[(z & 15) << 4 | x & 15] > y; }

    /**
     * The highest block other than leaves in each column, by the height map that the game saves. Old chunks that a newer
     * version has only loaded in part lack that map, so then this looks at the blocks.
     */
    int[] cover() {
        if (cover != null) return cover;
        cover = new int[256];
        if (chunk.get("Heightmaps") instanceof Map<?, ?> maps && maps.get("MOTION_BLOCKING_NO_LEAVES") instanceof long[] heights
            && heights.length == HEIGHT_LONGS && chunk.get("yPos") instanceof Number lowest) {
            for (int i = 0; i < 256; i++) cover[i] = lowest.intValue() * 16 + (int) (heights[i / 7] >>> i % 7 * 9 & 511) - 1;
            return cover;
        }
        Arrays.fill(cover, Integer.MIN_VALUE);
        for (Section s : sections)
            s.each(name -> GROUND.matcher(name).matches(), i -> cover[i & 255] = Math.max(cover[i & 255], s.bottom() + (i >> 8)));
        return cover;
    }
}
