package local.chunkrefresh;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Reads the time players spent in a chunk (InhabitedTime) quickly, for scanning whole worlds, and notices block names
 * that hint at a player. Not thread-safe.
 *
 * <p>It reads the file in large pieces, reuses its buffers, and steps over all other data without building objects.
 * Anything unusual goes to {@link Chunks#readChunk}, which has the final say on whether a chunk is readable.
 */
final class PlayTime implements AutoCloseable {
    /** Larger than the biggest chunk a region file can hold (255 sectors). */
    private static final int PIECE = 1 << 20;
    private static final byte[] NAME = "InhabitedTime".getBytes(StandardCharsets.US_ASCII);

    private final Inflater inflater = new Inflater();
    private final byte[] piece = new byte[PIECE];
    private final Map<String, Boolean> typical = new HashMap<>();
    private byte[] nbt = new byte[1 << 18];
    private RandomAccessFile file;
    private long pieceStart;
    private int pieceLength;
    // The chunk being walked.
    private byte[] b;
    private int at;
    private int end;
    private boolean sawTypicalBlock;

    void open(RandomAccessFile region) {
        file = region;
        pieceLength = 0;
    }

    /** The play time in ticks, or null if the chunk does not have one. Ask for chunks in file order. */
    Number read(int location, Path folder, int cx, int cz) throws IOException {
        sawTypicalBlock = false;
        try {
            return readFast(location);
        } catch (IOException | DataFormatException | IndexOutOfBoundsException e) {
            sawTypicalBlock = true;   // unknown, so let the full reader look
            return Chunks.readChunk(file, location, folder, cx, cz).get("InhabitedTime") instanceof Number n ? n : null;
        }
    }

    /** Whether the last chunk read contains a name for which {@link PlacedBlocks#isTypical} holds. */
    boolean sawTypicalBlock() { return sawTypicalBlock; }

    private Number readFast(int location) throws IOException, DataFormatException {
        long start = (location >>> 8) * 4096L;
        int room = (location & 0xff) * 4096;
        if (start < pieceStart || start + room > pieceStart + pieceLength) fill(start);
        int from = Math.toIntExact(start - pieceStart);
        if (from + 5 > pieceLength) throw new IndexOutOfBoundsException();
        int length = ByteBuffer.wrap(piece).getInt(from);
        if (length < 1 || length > room || from + 4 + length > pieceLength) throw new IndexOutOfBoundsException();
        switch (piece[from + 4]) {
            case 2 -> {
                inflater.reset();
                inflater.setInput(piece, from + 5, length - 1);
                end = 0;
                for (int n; (n = inflater.inflate(nbt, end, nbt.length - end)) > 0; ) {
                    end += n;
                    if (end == nbt.length) nbt = Arrays.copyOf(nbt, nbt.length * 2);
                }
                b = nbt;
                at = 0;
            }
            case 3 -> {
                b = piece;
                at = from + 5;
                end = at + length - 1;
            }
            default -> throw new IOException("handled by the full reader");
        }
        return walkRoot();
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
            boolean wanted = at - name == NAME.length + 2 && Arrays.equals(b, name + 2, at, NAME, 0, NAME.length);
            int value = at;
            skip(type);
            if (wanted) {
                if (type == 4) found = ByteBuffer.wrap(b).getLong(value);
                else throw new IOException("unexpected type, handled by the full reader");
            }
        }
        return found;
    }

    private void skip(int type) throws IOException {
        switch (type) {
            case 1 -> move(1);
            case 2 -> move(2);
            case 3, 5 -> move(4);
            case 4, 6 -> move(8);
            case 7 -> move(length());
            case 8 -> {
                int from = at + 2;
                text();
                if (!sawTypicalBlock)
                    sawTypicalBlock = typical.computeIfAbsent(new String(b, from, at - from, StandardCharsets.US_ASCII), PlacedBlocks::isTypical);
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
        return Math.max(0, (b[at - 4] & 0xff) << 24 | (b[at - 3] & 0xff) << 16 | (b[at - 2] & 0xff) << 8 | b[at - 1] & 0xff);
    }

    private void text() throws IOException {
        move(2);
        int n = (b[at - 2] & 0xff) << 8 | b[at - 1] & 0xff;
        move(n);
        // Only plain ASCII is certain to be valid here.
        for (int i = at - n; i < at; i++) if (b[i] < 0) throw new IOException("handled by the full reader");
    }

    private void move(long n) {
        if (n > end - at) throw new IndexOutOfBoundsException();
        at += (int) n;
    }

    @Override public void close() { inflater.end(); }
}
