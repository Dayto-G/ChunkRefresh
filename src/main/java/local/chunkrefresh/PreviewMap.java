package local.chunkrefresh;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * A picture of the overworld from above. Each chunk is tinted by what happens to it, over its terrain if that is known. North is up.
 * Written without Java's own graphics, because servers often lack the fonts those need.
 */
final class PreviewMap {
    enum Kind {
        REMOVED("REMOVED AND GENERATED AGAIN", "BECOMES NEW LAND", 0xd9483b), NEAR("KEPT: IN THE RADIUS", "ALWAYS KEPT AREA", 0x2e8b57),
        LISTED("KEPT: YOUR KEEP LIST", "YOUR KEEP LIST", 0xf2f2f2),
        PLAYED("KEPT: PLAY TIME", "LONG PLAY TIME", 0x4a9dff), BUILT("KEPT: PLACED BLOCKS", "BUILDS AND ROADS", 0xffd23f),
        /** One name for caves, stairways and structures, so that the map does not tell more than that someone was there. */
        LIT("KEPT: LIT WITH TORCHES", "LIT WITH TORCHES", 0x9dff2e), PORTAL("KEPT: PORTAL", "PORTAL", 0xa64dff),
        ENTITY("KEPT: PETS AND DECORATIONS", "PETS AND DECOR", 0x35e0d0),
        PLAYER("KEPT: PLAYER OR RESPAWN POINT", "PLAYER OR BED", 0xff8ad8), UNREADABLE("KEPT: COULD NOT BE READ", "NOT READABLE", 0x8c8c8c),
        PAINTED("KEPT: PAINTED BY HAND", "PAINTED TO KEEP", 0xffffff), ERASED("REMOVED: PAINTED BY HAND", "PAINTED TO RENEW", 0xff7a1a);

        final String label;
        /** For the legend of the map in the game, which has little room. */
        final String brief;
        final int color;

        Kind(String label, String brief, int color) { this.label = label; this.brief = brief; this.color = color; }

        boolean stays() { return this != REMOVED && this != ERASED; }
    }

    private static final Kind[] KINDS = Kind.values();
    /** Added to a kind for the line around chunks that stay. */
    private static final int EDGE = 32;
    /** Added to a kind for chunks without any land to show. They get stripes, so that they do not look like a color over the land. */
    private static final int EMPTY = 16;
    private static final int BACKGROUND = KINDS.length, GRID = BACKGROUND + 1, TEXT = BACKGROUND + 2;
    static final int NOTHING = 0x1b1e23;
    private static final int MOST_PIXELS = 4000;
    private static final int LEFT = 110, TOP = 34, LINE = 22;
    private static final String GLYPHS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-:+";
    /** Five columns per character, the lowest bit at the top. */
    private static final String FONT = "7E1111117E7F494949363E414141227F4141221C7F494949417F090909013E4149497A7F0808087F00417F41002040413F017F081422417F40404040"
        + "7F020C027F7F0408107F3E4141413E7F090909063E4151215E7F09192946464949493101017F01013F4040403F1F2040201F3F4038403F63140814630708700807"
        + "61514945433E5149453E00427F400042615149462141454B311814127F1027454545393C4A494930017109050336494949360649" + "49291E" + "0808080808" + "0036360000" + "08083E0808";

    private final Map<Long, Kind> chunks = new HashMap<>();
    private final Terrain terrain;
    private final String title;
    /** Makes text and margins larger on large pictures. */
    private int zoom = 1;
    private int width;
    private int height;
    private byte[] pixels;
    private byte[] ground;

    /** @param terrain null for plain squares */
    PreviewMap(Terrain terrain, String title) { this.terrain = terrain; this.title = title; }

    /** The most detail that still gives a picture of a reasonable size: 1, 2, 4, 8 or 16. */
    static int blocksPerPixel(int longestSideInChunks) {
        int blocks = 1;
        while (blocks < 16 && longestSideInChunks * (16L / blocks) > MOST_PIXELS) blocks *= 2;
        return blocks;
    }

    void add(int cx, int cz, Kind kind) { chunks.put(Chunks.key(cx, cz), kind); }

    /** Writes a PNG. Does nothing if there are no chunks. */
    void save(Path file) throws IOException {
        if (chunks.isEmpty()) return;
        int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (long k : chunks.keySet()) {
            int x = (int) (k >> 32), z = (int) k;
            x0 = Math.min(x0, x); x1 = Math.max(x1, x);
            z0 = Math.min(z0, z); z1 = Math.max(z1, z);
        }
        int longest = Math.max(x1 - x0, z1 - z0) + 1;
        int size = 16 / (terrain == null ? blocksPerPixel(longest) : terrain.blocksPerPixel());   // pixels per chunk
        int shrink = Math.ceilDiv(longest, MOST_PIXELS);                // chunks per pixel, for huge worlds
        int mapWidth = Math.ceilDiv(x1 - x0 + 1, shrink) * size, mapHeight = Math.ceilDiv(z1 - z0 + 1, shrink) * size;
        zoom = Math.clamp(Math.max(mapWidth, mapHeight) / 1400, 1, 3);
        int left = LEFT * zoom, top = TOP * zoom, line = LINE * zoom;
        width = Math.max(left + mapWidth + 20, 560 * zoom);
        height = top + mapHeight + 20 * zoom + line * (Kind.values().length + 3);
        pixels = new byte[width * height];
        ground = new byte[width * height];
        java.util.Arrays.fill(pixels, (byte) BACKGROUND);

        int[] counts = new int[Kind.values().length];
        boolean anyEmpty = false;
        for (var e : chunks.entrySet()) {
            Kind kind = e.getValue();
            counts[kind.ordinal()]++;
            int cx = (int) (e.getKey() >> 32), cz = (int) (long) e.getKey();
            int px = left + ((int) (e.getKey() >> 32) - x0) / shrink * size, py = top + ((int) (long) e.getKey() - z0) / shrink * size;
            // Where chunks share a pixel, show the rarer kinds.
            if (shrink == 1 || pixels[py * width + px] == BACKGROUND || (pixels[py * width + px] & EMPTY - 1) < kind.ordinal()) {
                byte[] tile = terrain == null ? null : terrain.tile(cx, cz);
                boolean empty = terrain != null && tile == null;
                anyEmpty |= empty;
                fill(px, py, size, size, kind.ordinal() + (empty ? EMPTY : 0));
                for (int row = 0; row < size; row++)
                    if (tile != null) System.arraycopy(tile, row * size, ground, (py + row) * width + px, size);
                    else java.util.Arrays.fill(ground, (py + row) * width + px, (py + row) * width + px + size, (byte) 0);
            }
            if (size < 4 || kind == Kind.REMOVED) continue;
            int edge = kind.ordinal() + EDGE, thick = size / 8 + 1;
            if (chunks.get(Chunks.key(cx - 1, cz)) != kind) fill(px, py, thick, size, edge);
            if (chunks.get(Chunks.key(cx + 1, cz)) != kind) fill(px + size - thick, py, thick, size, edge);
            if (chunks.get(Chunks.key(cx, cz - 1)) != kind) fill(px, py, size, thick, edge);
            if (chunks.get(Chunks.key(cx, cz + 1)) != kind) fill(px, py + size - thick, size, thick, edge);
        }

        double perBlock = size / 16.0 / shrink;
        int step = 100;
        for (int i = 0; step * perBlock < 90 * zoom; i++) step = i % 3 == 1 ? step / 2 * 5 : step * 2;   // 100, 200, 500, 1000...
        for (int x = Math.ceilDiv(x0 * 16, step) * step; x <= x1 * 16 + 15; x += step) {
            int px = left + (int) ((x - x0 * 16) * perBlock);
            fill(px, top - 6, 1, mapHeight + 6, GRID);
            text(String.valueOf(x), px - String.valueOf(x).length() * 6 * zoom, 10 * zoom);
        }
        for (int z = Math.ceilDiv(z0 * 16, step) * step; z <= z1 * 16 + 15; z += step) {
            int py = top + (int) ((z - z0 * 16) * perBlock);
            fill(left - 6, py, mapWidth + 6, 1, GRID);
            text(String.valueOf(z), left - (12 + String.valueOf(z).length() * 12) * zoom, py - 7 * zoom);
        }
        text("Z   X", 10 * zoom, 10 * zoom);

        int y = top + mapHeight + 20 * zoom;
        text(title, 10 * zoom, y);
        y += line;
        for (Kind k : Kind.values()) {
            if (counts[k.ordinal()] == 0) continue;
            fill(10 * zoom, y, 14 * zoom, 14 * zoom, k.ordinal());
            text(k.label + ": " + counts[k.ordinal()], 32 * zoom, y);
            y += line;
        }
        if (anyEmpty) {
            fill(10 * zoom, y, 14 * zoom, 14 * zoom, Kind.REMOVED.ordinal() + EMPTY);
            text("STRIPES: NO LAND THERE YET", 32 * zoom, y);
            y += line;
        }
        height = y;   // drop the unused legend lines
        write(file);
    }

    private void fill(int x, int y, int w, int h, int color) {
        for (int j = Math.max(0, y); j < Math.min(height, y + h); j++)
            for (int i = Math.max(0, x); i < Math.min(width, x + w); i++) pixels[j * width + i] = (byte) color;
    }

    private void text(String s, int x, int y) { letters(s, (column, row) -> fill(x + column * 2 * zoom, y + row * 2 * zoom, 2 * zoom, 2 * zoom, TEXT)); }

    interface Dot { void at(int column, int row); }

    /** Gives the dots that make up a text. Letters are 5 wide and 7 high, with 1 between them. */
    static void letters(String s, Dot dot) {
        for (int c = 0; c < s.length(); c++) {
            int glyph = GLYPHS.indexOf(s.toUpperCase(Locale.ROOT).charAt(c));
            if (glyph < 0) continue;
            for (int column = 0; column < 5; column++) {
                int bits = Integer.parseInt(FONT, glyph * 10 + column * 2, glyph * 10 + column * 2 + 2, 16);
                for (int row = 0; row < 7; row++) if ((bits >> row & 1) != 0) dot.at(c * 6 + column, row);
            }
        }
    }

    private void write(Path file) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
            ByteArrayOutputStream header = new ByteArrayOutputStream();
            DataOutputStream h = new DataOutputStream(header);
            h.writeInt(width);
            h.writeInt(height);
            h.write(new byte[] {8, 2, 0, 0, 0});   // red, green and blue, 8 bits each
            part(out, "IHDR", header.toByteArray());
            Deflater fast = new Deflater(Deflater.BEST_SPEED);
            try (DeflaterOutputStream z = new DeflaterOutputStream(new Parts(out), fast, 1 << 16)) {
                byte[] row = new byte[1 + width * 3];
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int rgb = color(pixels[y * width + x], ground[y * width + x], (x + y) / (4 * zoom) % 2 == 0);
                        row[1 + x * 3] = (byte) (rgb >> 16);
                        row[2 + x * 3] = (byte) (rgb >> 8);
                        row[3 + x * 3] = (byte) rgb;
                    }
                    z.write(row);
                }
            } finally {
                fast.end();
            }
            part(out, "IEND", new byte[0]);
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private int color(int pixel, byte below, boolean stripe) {
        if (pixel == BACKGROUND) return NOTHING;
        if (pixel == GRID) return 0x4b515b;
        if (pixel == TEXT) return 0xe8eaed;
        if (pixel >= EDGE) return KINDS[pixel - EDGE].color;
        if (pixel >= EMPTY) return empty(KINDS[pixel - EMPTY], stripe);
        return (below & 0xff) < 4 ? KINDS[pixel].color : tint(KINDS[pixel], terrain.rgb(below));
    }

    /** The color of a chunk without any land to show. */
    static int empty(Kind kind, boolean stripe) { return mix(NOTHING, kind.color, stripe ? 45 : 15); }

    /** The color of land in a chunk of this kind. */
    static int tint(Kind kind, int land) {
        if (kind == Kind.NEAR) return land;
        if (kind.stays()) return mix(land, kind.color, 12);
        int gray = ((land >> 16 & 255) * 3 + (land >> 8 & 255) * 6 + (land & 255)) / 10;   // or red over blue water would look purple
        return mix(mix(land, gray * 0x10101, 75), kind.color, 45);
    }

    static int mix(int a, int b, int percent) {
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) out |= ((a >> shift & 255) * (100 - percent) + (b >> shift & 255) * percent) / 100 << shift;
        return out;
    }

    /** Writes everything as IDAT parts, so that the picture is never in memory as a whole. */
    private static final class Parts extends OutputStream {
        private final OutputStream out;

        Parts(OutputStream out) { this.out = out; }

        @Override public void write(int b) throws IOException { write(new byte[] {(byte) b}, 0, 1); }

        @Override public void write(byte[] b, int from, int n) throws IOException {
            if (n > 0) part(out, "IDAT", java.util.Arrays.copyOfRange(b, from, from + n));
        }
    }

    private static void part(OutputStream out, String type, byte[] data) throws IOException {
        byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(data);
        DataOutputStream d = new DataOutputStream(out);
        d.writeInt(data.length);
        d.write(name);
        d.write(data);
        d.writeInt((int) crc.getValue());
    }
}
