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
import java.util.zip.DeflaterOutputStream;

/**
 * A picture of the overworld with one square per chunk, colored by what happens to it. North is up.
 * Written without Java's own graphics, because servers often lack the fonts those need.
 */
final class PreviewMap {
    enum Kind {
        REMOVED("REMOVED AND GENERATED AGAIN", 0xd9483b), NEAR("KEPT: IN THE RADIUS", 0x2e8b57), LISTED("KEPT: YOUR KEEP LIST", 0xf2f2f2),
        PLAYED("KEPT: PLAY TIME", 0x4a9dff), BUILT("KEPT: PLACED BLOCKS", 0xffd23f), PORTAL("KEPT: PORTAL", 0xa64dff),
        ENTITY("KEPT: PETS AND DECORATIONS", 0x35e0d0), PLAYER("KEPT: PLAYER OR RESPAWN POINT", 0xff8ad8), UNREADABLE("KEPT: COULD NOT BE READ", 0x8c8c8c);

        final String label;
        final int color;

        Kind(String label, int color) { this.label = label; this.color = color; }
    }

    private static final int BACKGROUND = Kind.values().length, GRID = BACKGROUND + 1, TEXT = BACKGROUND + 2;
    private static final int MOST_PIXELS = 4000;
    private static final int LEFT = 110, TOP = 34, LINE = 22;
    private static final String GLYPHS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-:";
    /** Five columns per character, the lowest bit at the top. */
    private static final String FONT = "7E1111117E7F494949363E414141227F4141221C7F494949417F090909013E4149497A7F0808087F00417F41002040413F017F081422417F40404040"
        + "7F020C027F7F0408107F3E4141413E7F090909063E4151215E7F09192946464949493101017F01013F4040403F1F2040201F3F4038403F63140814630708700807"
        + "61514945433E5149453E00427F400042615149462141454B311814127F1027454545393C4A494930017109050336494949360649" + "49291E" + "0808080808" + "0036360000";

    private final Map<Long, Kind> chunks = new HashMap<>();
    private int width;
    private int height;
    private byte[] pixels;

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
        int size = Math.clamp(1200 / longest, 1, 12);                   // pixels per chunk
        int shrink = Math.ceilDiv(longest, MOST_PIXELS);                // chunks per pixel, for huge worlds
        int mapWidth = Math.ceilDiv(x1 - x0 + 1, shrink) * size, mapHeight = Math.ceilDiv(z1 - z0 + 1, shrink) * size;
        width = Math.max(LEFT + mapWidth + 20, 560);
        height = TOP + mapHeight + 20 + LINE * (Kind.values().length + 1);
        pixels = new byte[width * height];
        java.util.Arrays.fill(pixels, (byte) BACKGROUND);

        int[] counts = new int[Kind.values().length];
        for (var e : chunks.entrySet()) {
            Kind kind = e.getValue();
            counts[kind.ordinal()]++;
            int px = LEFT + ((int) (e.getKey() >> 32) - x0) / shrink * size, py = TOP + ((int) (long) e.getKey() - z0) / shrink * size;
            // Where chunks share a pixel, show the rarer kinds.
            if (shrink == 1 || pixels[py * width + px] == BACKGROUND || pixels[py * width + px] < kind.ordinal()) fill(px, py, size, size, kind.ordinal());
        }

        double perBlock = size / 16.0 / shrink;
        int step = 100;
        for (int i = 0; step * perBlock < 90; i++) step = i % 3 == 1 ? step / 2 * 5 : step * 2;   // 100, 200, 500, 1000...
        for (int x = Math.ceilDiv(x0 * 16, step) * step; x <= x1 * 16 + 15; x += step) {
            int px = LEFT + (int) ((x - x0 * 16) * perBlock);
            fill(px, TOP - 6, 1, mapHeight + 6, GRID);
            text(String.valueOf(x), px - String.valueOf(x).length() * 6, 10);
        }
        for (int z = Math.ceilDiv(z0 * 16, step) * step; z <= z1 * 16 + 15; z += step) {
            int py = TOP + (int) ((z - z0 * 16) * perBlock);
            fill(LEFT - 6, py, mapWidth + 6, 1, GRID);
            text(String.valueOf(z), LEFT - 12 - String.valueOf(z).length() * 12, py - 7);
        }
        text("Z   X", 10, 10);

        int y = TOP + mapHeight + 20;
        for (Kind k : Kind.values()) {
            if (counts[k.ordinal()] == 0) continue;
            fill(10, y, 14, 14, k.ordinal());
            text(k.label + ": " + counts[k.ordinal()], 32, y);
            y += LINE;
        }
        height = y;   // drop the unused legend lines
        write(file);
    }

    private void fill(int x, int y, int w, int h, int color) {
        for (int j = Math.max(0, y); j < Math.min(height, y + h); j++)
            for (int i = Math.max(0, x); i < Math.min(width, x + w); i++) pixels[j * width + i] = (byte) color;
    }

    private void text(String s, int x, int y) {
        for (int c = 0; c < s.length(); c++) {
            int glyph = GLYPHS.indexOf(s.toUpperCase(Locale.ROOT).charAt(c));
            if (glyph < 0) continue;
            for (int column = 0; column < 5; column++) {
                int bits = Integer.parseInt(FONT, glyph * 10 + column * 2, glyph * 10 + column * 2 + 2, 16);
                for (int row = 0; row < 7; row++) if ((bits >> row & 1) != 0) fill(x + c * 12 + column * 2, y + row * 2, 2, 2, TEXT);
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
            h.write(new byte[] {8, 3, 0, 0, 0});   // 8 bits per pixel, with a palette
            part(out, "IHDR", header.toByteArray());
            ByteArrayOutputStream palette = new ByteArrayOutputStream();
            for (Kind k : Kind.values()) color(palette, k.color);
            color(palette, 0x1b1e23);
            color(palette, 0x4b515b);
            color(palette, 0xe8eaed);
            part(out, "PLTE", palette.toByteArray());
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (DeflaterOutputStream z = new DeflaterOutputStream(data)) {
                for (int y = 0; y < height; y++) {
                    z.write(0);
                    z.write(pixels, y * width, width);
                }
            }
            part(out, "IDAT", data.toByteArray());
            part(out, "IEND", new byte[0]);
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void color(ByteArrayOutputStream out, int rgb) { out.write(rgb >> 16); out.write(rgb >> 8); out.write(rgb); }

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
