package local.chunkrefresh;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Reads chunks quickly, for scanning whole worlds: the time players spent there (InhabitedTime), whether block names
 * hint at a player, and what the chunk looks like from above. Not thread-safe.
 *
 * <p>It reads the file in large pieces, reuses its buffers, and steps over all other data without building objects.
 * Anything unusual goes to {@link Chunks#readPlayTime}, which has the final say on whether a chunk is readable.
 */
final class ChunkReader implements AutoCloseable {
    /** Larger than the biggest chunk a region file can hold (255 sectors). */
    private static final int PIECE = 1 << 20;
    private static final byte[] TIME = ascii("InhabitedTime"), SECTIONS = ascii("sections"), Y = ascii("Y"), STATES = ascii("block_states"),
        PALETTE = ascii("palette"), DATA = ascii("data"), HEIGHTS = ascii("Heightmaps"), SURFACE = ascii("WORLD_SURFACE"),
        SEA_FLOOR = ascii("OCEAN_FLOOR"), LOWEST = ascii("yPos"), LEVEL = ascii("Level");
    /** A height map of a world of normal height: 256 numbers of 9 bits, 7 to a long. */
    private static final int HEIGHT_LONGS = 37;
    /** How far to look down through glass, torches and the like. */
    private static final int LOOK_DOWN = 64;

    private final Inflater inflater = new Inflater();
    private final byte[] piece = new byte[PIECE];
    private final Terrain terrain;
    /** All texts seen so far, by hash. Chunks repeat the same few hundred names, so this avoids making strings. */
    private Word[] words = new Word[1 << 12];
    private int wordCount;
    private byte[] nbt = new byte[1 << 18];
    private RandomAccessFile file;
    private long pieceStart;
    private int pieceLength;
    // The chunk being walked.
    private byte[] b;
    private int start;
    private int at;
    private int end;
    private boolean sawTypicalBlock;
    private boolean sawPortal;
    // Where its sections are, for drawing it.
    private int sections;
    private int[] sectionY = new int[32];
    private int[] paletteAt = new int[32];
    private int[] dataAt = new int[32];
    private Word[][] palettes = new Word[32][];
    private int surfaceAt;
    private int seaFloorAt;
    private int lowestSection;
    private final int[] height = new int[256];
    private final int[] seaFloor = new int[256];
    private final int[] times = new int[256];

    private static final class Word {
        final byte[] text;
        final boolean typical;
        final boolean portal;
        final boolean water;
        final boolean air;
        int color = -1;

        Word(byte[] text) {
            this.text = text;
            String s = string();
            typical = PlacedBlocks.isTypical(s);
            portal = PlacedBlocks.isPortal(s);
            water = s.equals("minecraft:water");
            air = s.equals("minecraft:air") || s.equals("minecraft:cave_air") || s.equals("minecraft:void_air");
        }

        String string() { return new String(text, StandardCharsets.ISO_8859_1); }
    }

    /** @param terrain null if nothing has to be drawn */
    ChunkReader(Terrain terrain) { this.terrain = terrain; }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    void open(RandomAccessFile region) {
        file = region;
        pieceLength = 0;
    }

    /** The play time in ticks, or null if the chunk does not have one. Ask for chunks in file order. */
    Number read(int location, Path folder, int cx, int cz) throws IOException {
        sawTypicalBlock = sawPortal = false;
        sections = surfaceAt = seaFloorAt = lowestSection = 0;
        try {
            return readFast(location, folder, cx, cz);
        } catch (IOException | DataFormatException | IndexOutOfBoundsException e) {
            sawTypicalBlock = sawPortal = true;   // unknown, so let the full reader look
            b = null;
            surfaceAt = 0;
            return Chunks.readPlayTime(file, location, folder, cx, cz);
        }
    }

    /** Whether the last chunk read contains a name for which {@link PlacedBlocks#isTypical} holds. */
    boolean sawTypicalBlock() { return sawTypicalBlock; }

    /** Whether it contains a portal that players made. */
    boolean sawPortal() { return sawPortal; }

    /** The given tags of the last chunk read, as objects. */
    Map<String, Object> tags(int location, Path folder, int cx, int cz, Set<String> tags) throws IOException {
        return b == null ? Chunks.readChunk(file, location, folder, cx, cz, tags)
            : Nbt.readRoot(new ByteArrayInputStream(b, start, end - start), tags);
    }

    private Number readFast(int location, Path folder, int cx, int cz) throws IOException, DataFormatException {
        long offset = (location >>> 8) * 4096L;
        int room = (location & 0xff) * 4096;
        if (offset < pieceStart || offset + room > pieceStart + pieceLength) fill(offset);
        int from = Math.toIntExact(offset - pieceStart);
        if (from + 5 > pieceLength) throw new IndexOutOfBoundsException();
        int length = ByteBuffer.wrap(piece).getInt(from);
        if (length < 1 || length > room || from + 4 + length > pieceLength) throw new IndexOutOfBoundsException();
        switch (piece[from + 4]) {
            case 2 -> inflate(piece, from + 5, length - 1);
            case (byte) 0x82 -> {   // too big for the region file, so in a file of its own
                byte[] own = Files.readAllBytes(folder.resolve("c." + cx + "." + cz + ".mcc"));
                inflate(own, 0, own.length);
            }
            case 3 -> {
                b = piece;
                at = from + 5;
                end = at + length - 1;
            }
            default -> throw new IOException("handled by the full reader");
        }
        start = at;
        return walkRoot();
    }

    private void inflate(byte[] from, int offset, int length) throws DataFormatException {
        inflater.reset();
        inflater.setInput(from, offset, length);
        end = 0;
        for (int n; (n = inflater.inflate(nbt, end, nbt.length - end)) > 0; ) {
            end += n;
            if (end == nbt.length) nbt = Arrays.copyOf(nbt, nbt.length * 2);
        }
        b = nbt;
        at = 0;
    }

    private void fill(long start) throws IOException {
        pieceStart = start;
        pieceLength = 0;
        file.seek(start);
        for (int n; pieceLength < PIECE && (n = file.read(piece, pieceLength, PIECE - pieceLength)) > 0; ) pieceLength += n;
    }

    // Walks the whole chunk, also after the value is found: a chunk with damage further on must be noticed and kept.

    private Number walkRoot() throws IOException {
        if (next() != 10) throw new IOException("not an NBT compound");
        text();
        Number found = null;
        for (int type; (type = next()) != 0; ) {
            int name = at;
            text();
            if (is(name, TIME)) {
                if (type != 4) throw new IOException("unexpected type, handled by the full reader");
                move(8);
                found = longAt(at - 8);
            } else if (type == 10 && is(name, LEVEL)) {
                walkOld();
            } else if (terrain == null) {
                skip(type);
            } else if (type == 9 && is(name, SECTIONS) && b[at] == 10) {
                next();
                for (int n = length(); n > 0; n--) walkSection();
            } else if (type == 10 && is(name, HEIGHTS)) {
                walkHeights();
            } else {
                int value = at;
                skip(type);
                if (type == 3 && is(name, LOWEST)) lowestSection = intAt(value);
            }
        }
        return found;
    }

    /** What a chunk from before Minecraft 1.18 has in "Level". Only a play time of 0 tells that nobody was there. */
    private void walkOld() throws IOException {
        boolean unvisited = false;
        for (int type; (type = next()) != 0; ) {
            int name = at;
            text();
            int value = at;
            skip(type);
            if (type == 4 && is(name, TIME)) unvisited = longAt(value) == 0;
        }
        if (!unvisited) throw new IOException("handled by the full reader");
    }

    private void walkSection() throws IOException {
        if (sections == sectionY.length) {
            sectionY = Arrays.copyOf(sectionY, sections * 2);
            paletteAt = Arrays.copyOf(paletteAt, sections * 2);
            dataAt = Arrays.copyOf(dataAt, sections * 2);
            palettes = Arrays.copyOf(palettes, sections * 2);
        }
        int s = sections++;
        paletteAt[s] = dataAt[s] = 0;
        palettes[s] = null;
        for (int type; (type = next()) != 0; ) {
            int name = at;
            text();
            if (type == 1 && is(name, Y)) sectionY[s] = b[at];
            if (type != 10 || !is(name, STATES)) { skip(type); continue; }
            for (int inner; (inner = next()) != 0; ) {
                name = at;
                text();
                if (inner == 9 && is(name, PALETTE)) paletteAt[s] = at;
                if (inner == 12 && is(name, DATA)) dataAt[s] = at;
                skip(inner);
            }
        }
    }

    private void walkHeights() throws IOException {
        for (int type; (type = next()) != 0; ) {
            int name = at;
            text();
            int value = at;
            skip(type);
            if (type != 12 || intAt(value) != HEIGHT_LONGS) continue;
            if (is(name, SURFACE)) surfaceAt = value + 4;
            if (is(name, SEA_FLOOR)) seaFloorAt = value + 4;
        }
    }

    /** Draws the last chunk read from above into the terrain, if it has any blocks. */
    void draw(int cx, int cz) {
        if (terrain == null || b == null) return;
        int step = terrain.blocksPerPixel(), size = 16 / step;
        byte[] tile = new byte[size * size];
        try {
            if (!findHeights()) return;
            for (int pz = 0; pz < size; pz++)
                for (int px = 0; px < size; px++) tile[pz * size + px] = pixel(px * step, pz * step, step);
        } catch (RuntimeException e) {
            return;   // a picture must not decide whether a chunk is readable
        }
        terrain.put(cx, cz, tile);
    }

    /**
     * Finds the surface. The game saves it, but not for old chunks that a newer version has only loaded in part, as
     * happens around new land after an update. Those have all their blocks, so then this looks at the blocks.
     *
     * @return false if there are no blocks
     */
    private boolean findHeights() {
        int top = -1;
        for (int s = 0; s < sections; s++) {
            if (paletteAt[s] == 0) continue;
            if (palettes[s] == null) palettes[s] = palette(paletteAt[s]);
            for (Word w : palettes[s]) if (!w.air) { top = Math.max(top, (sectionY[s] - lowestSection) * 16 + 15); break; }
        }
        if (top < 0) return false;
        for (int i = 0; i < 256; i++) {
            int x = i & 15, z = i >> 4;
            if (surfaceAt != 0) {
                height[i] = heightAt(surfaceAt, i);
            } else {
                int y = top;
                while (y >= 0 && isAir(block(x, y, z))) y--;
                height[i] = y + 1;
            }
            if (seaFloorAt != 0) {
                seaFloor[i] = heightAt(seaFloorAt, i);
            } else {
                int y = height[i] - 1;
                for (Word w; y >= 0 && (w = block(x, y, z)) != null && w.water; ) y--;
                seaFloor[i] = y + 1;
            }
        }
        return true;
    }

    private static boolean isAir(Word block) { return block == null || block.air; }

    /** The most common color in a square of blocks. A block that people build with goes first, or roads would vanish on large maps. */
    private byte pixel(int x0, int z0, int step) {
        int best = 0, most = 0;
        for (int z = z0; z < z0 + step; z++)
            for (int x = x0; x < x0 + step; x++) {
                int seen = look(x, z);
                if (step == 1) return (byte) seen;
                if (seen > 255) { seen &= 255; times[seen] += 256; }
                if (seen != 0 && ++times[seen] > most) { most = times[seen]; best = seen; }
            }
        Arrays.fill(times, 0);
        return (byte) best;
    }

    /** What is seen from above in one column: a pixel, plus 256 if people build with that block. */
    private int look(int x, int z) {
        int top = height[z << 4 | x] - 1;
        for (int y = top; y >= Math.max(0, top - LOOK_DOWN); y--) {
            Word block = block(x, y, z);
            if (block == null) continue;
            if (block.color < 0) block.color = terrain.number(block.string());
            if (block.color == 0) continue;
            int light;
            if (block.water) {
                int depth = y + 1 - seaFloor[z << 4 | x];
                light = depth < 4 ? Terrain.LIGHT : depth < 9 ? Terrain.NORMAL : Terrain.DARK;
            } else {   // slopes that face north are lighter, as on the game's maps
                int rise = z > 0 ? height[z << 4 | x] - height[z - 1 << 4 | x] : height[16 | x] - height[x];
                light = rise > 0 ? Terrain.LIGHT : rise < 0 ? Terrain.DARK : Terrain.NORMAL;
            }
            return block.color << 2 | light | (block.typical ? 256 : 0);
        }
        return 0;
    }

    /** A height above the bottom of the world. */
    private int heightAt(int map, int column) { return (int) (longAt(map + column / 7 * 8) >>> column % 7 * 9) & 511; }

    /** @param y counted from the bottom of the world */
    private Word block(int x, int y, int z) {
        int wanted = lowestSection + (y >> 4);
        for (int s = 0; s < sections; s++) {
            if (sectionY[s] != wanted || paletteAt[s] == 0) continue;
            if (palettes[s] == null) palettes[s] = palette(paletteAt[s]);
            if (dataAt[s] == 0) return palettes[s].length == 0 ? null : palettes[s][0];
            int bits = ChunkBlocks.bitsPerBlock(palettes[s].length), perLong = 64 / bits;
            int i = (y & 15) << 8 | z << 4 | x;
            if (i / perLong >= intAt(dataAt[s])) return null;
            int id = (int) (longAt(dataAt[s] + 4 + i / perLong * 8) >>> i % perLong * bits) & (1 << bits) - 1;
            return id < palettes[s].length ? palettes[s][id] : null;
        }
        return null;
    }

    /** Names of the blocks in a palette. See {@link ChunkBlocks} for the forms an entry can have. */
    private Word[] palette(int from) {
        int back = at;
        try {
            at = from;
            int type = next();
            Word[] out = new Word[length()];
            for (int i = 0; i < out.length; i++) {
                if (type == 8) {
                    out[i] = word();
                } else if (type == 10) {
                    for (int t; (t = next()) != 0; ) {
                        int name = at;
                        text();
                        int n = at - name - 2;
                        if (t == 8 && (n == 0 || n == 2 && b[name + 2] == 'i' || n == 4 && b[name + 2] == 'N')) out[i] = word();
                        else skip(t);
                    }
                }
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException(e);   // this part was walked before without trouble
        } finally {
            at = back;
        }
    }

    private boolean is(int name, byte[] wanted) {
        return (b[name] & 0xff) << 8 == (wanted.length & 0xff00) && (b[name + 1] & 0xff) == (wanted.length & 0xff)
            && Arrays.equals(b, name + 2, name + 2 + wanted.length, wanted, 0, wanted.length);
    }

    private int intAt(int i) { return (b[i] & 0xff) << 24 | (b[i + 1] & 0xff) << 16 | (b[i + 2] & 0xff) << 8 | b[i + 3] & 0xff; }

    private long longAt(int i) { return (long) intAt(i) << 32 | intAt(i + 4) & 0xffffffffL; }

    /** Reads a text and finds what is known about it. */
    private Word word() throws IOException {
        int from = at + 2;
        text();
        int hash = 1;
        for (int i = from; i < at; i++) hash = hash * 31 + b[i];
        for (int slot = hash ^ hash >>> 15; ; slot++) {
            Word w = words[slot &= words.length - 1];
            if (w == null) {
                w = new Word(Arrays.copyOfRange(b, from, at));
                if (++wordCount > words.length / 2) {   // signs and books hold endless different texts
                    Arrays.fill(words, null);
                    wordCount = 1;
                    slot = (hash ^ hash >>> 15) & words.length - 1;
                }
                return words[slot] = w;
            }
            if (Arrays.equals(w.text, 0, w.text.length, b, from, at)) return w;
        }
    }

    private void skip(int type) throws IOException {
        switch (type) {
            case 1 -> move(1);
            case 2 -> move(2);
            case 3, 5 -> move(4);
            case 4, 6 -> move(8);
            case 7 -> move(length());
            case 8 -> {
                Word w = word();
                sawTypicalBlock |= w.typical;
                sawPortal |= w.portal;
            }
            case 9 -> {
                int item = next();
                int n = length();
                int size = switch (item) { case 1 -> 1; case 2 -> 2; case 3, 5 -> 4; case 4, 6 -> 8; default -> 0; };
                if (size > 0) move((long) n * size);
                else for (int i = 0; i < n; i++) skip(item);
            }
            case 10 -> { for (int t; (t = next()) != 0; ) { text(); skip(t); } }
            case 11 -> move(length() * 4L);
            case 12 -> move(length() * 8L);
            default -> throw new IOException("bad NBT tag " + type);
        }
    }

    private byte next() {
        move(1);
        return b[at - 1];
    }

    private int length() {
        move(4);
        return Math.max(0, intAt(at - 4));
    }

    private void text() throws IOException {
        move(2);
        int n = (b[at - 2] & 0xff) << 8 | b[at - 1] & 0xff;
        move(n);
        for (int i = at - n; i < at; i++) {
            if (b[i] >= 0) continue;
            // Accented letters and the like: two or three bytes, as DataInput.readUTF wants them.
            int more = (b[i] & 0xe0) == 0xc0 ? 1 : (b[i] & 0xf0) == 0xe0 ? 2 : 0;
            if (more == 0 || i + more >= at) throw new IOException("not a valid text");
            for (; more > 0; more--) if ((b[++i] & 0xc0) != 0x80) throw new IOException("not a valid text");
        }
    }

    private void move(long n) {
        if (n > end - at) throw new IndexOutOfBoundsException();
        at += (int) n;
    }

    @Override public void close() { inflater.end(); }
}
