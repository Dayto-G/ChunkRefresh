package local.chunkrefresh;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToIntFunction;

/**
 * The saved world seen from above, as one small tile per chunk. Tiles are filled by the scan, from several threads.
 *
 * <p>A pixel is one byte: a color number (see {@link #rgb}) times four, plus how light it is. 0 means nothing is known.
 */
final class Terrain {
    /** Minecraft's own maps have about 60 colors, so the numbers fit. */
    private static final int MOST_COLORS = 64;
    private static final int[] BRIGHTNESS = {180, 220, 255};
    static final int DARK = 0, NORMAL = 1, LIGHT = 2;

    private final int blocksPerPixel;
    private final ToIntFunction<String> mapColor;
    private final Map<Integer, Integer> numbers = new ConcurrentHashMap<>();
    private final int[] colors = new int[MOST_COLORS];
    private final AtomicInteger used = new AtomicInteger();
    private final Map<Long, byte[]> tiles = new ConcurrentHashMap<>();

    /**
     * @param blocksPerPixel 1, 2, 4, 8 or 16
     * @param mapColor       the color of a block on a map, or 0 if maps look through it
     */
    Terrain(int blocksPerPixel, ToIntFunction<String> mapColor) {
        this.blocksPerPixel = blocksPerPixel;
        this.mapColor = mapColor;
    }

    int blocksPerPixel() { return blocksPerPixel; }

    void put(int cx, int cz, byte[] tile) { tiles.put(Chunks.key(cx, cz), tile); }

    /** Rows from north to south, or null if the chunk has no terrain that can be drawn. */
    byte[] tile(int cx, int cz) { return tiles.get(Chunks.key(cx, cz)); }

    /** The number of a block's color, or 0 to look through it. */
    int number(String block) {
        int rgb = mapColor.applyAsInt(block) & 0xffffff;
        // Maps look through torches, rails and glass, but those are what shows a road or a house.
        if (rgb == 0 && PlacedBlocks.isTypical(block))
            rgb = block.contains("torch") || block.contains("lantern") ? 0xffe27a : block.contains("glass") ? 0xb8d8e0 : 0xa8a29a;
        if (rgb == 0) return 0;
        return numbers.computeIfAbsent(rgb, c -> {
            int n = used.incrementAndGet();
            if (n >= MOST_COLORS) return MOST_COLORS - 1;
            colors[n] = c;
            return n;
        });
    }

    int rgb(byte pixel) {
        int c = colors[(pixel & 0xff) >> 2], light = BRIGHTNESS[pixel & 3];
        return (c >> 16) * light / 255 << 16 | (c >> 8 & 255) * light / 255 << 8 | (c & 255) * light / 255;
    }
}
