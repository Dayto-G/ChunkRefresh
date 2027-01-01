package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.zip.DeflaterOutputStream;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ScanTest {
    @TempDir Path folder;

    /** The fast reader must agree with the full reader on every chunk, damaged ones included. */
    @Test void fastReaderAgreesWithFullReader() throws IOException {
        Random random = new Random(1);
        Path file = folder.resolve("r.0.0.mca");
        int[] locations = new int[1024];
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "rw"); ChunkReader fast = new ChunkReader(new Terrain(1, s -> 1))) {
            for (int i = 0; i < 1024; i++) {
                byte[] nbt = chunk(random);
                if (i % 5 == 1) nbt[random.nextInt(nbt.length)] ^= (byte) (1 << random.nextInt(8));
                if (i % 5 == 2) nbt = java.util.Arrays.copyOf(nbt, random.nextInt(nbt.length));
                byte type = (byte) (i % 7 == 0 ? 3 : i % 97 == 0 ? 4 : 2);
                byte[] stored = nbt;
                if (type == 2) {
                    ByteArrayOutputStream z = new ByteArrayOutputStream();
                    try (DeflaterOutputStream d = new DeflaterOutputStream(z)) { d.write(nbt); }
                    stored = z.toByteArray();
                    if (i % 5 == 3) stored[random.nextInt(stored.length)] ^= (byte) (1 << random.nextInt(8));
                }
                int sectors = (stored.length + 5 + 4095) / 4096;
                locations[i] = (2 + i * 4) << 8 | sectors;
                f.seek((2 + i * 4) * 4096L);
                f.writeInt(i % 50 == 4 ? random.nextInt() : stored.length + 1);
                f.writeByte(type);
                f.write(stored);
            }
            fast.open(f);
            int unreadable = 0;
            for (int i = 0; i < 1024; i++) {
                int location = locations[i];
                Object expected = answer(() -> Chunks.readPlayTime(f, location, folder, 0, 0));
                assertEquals(expected, answer(() -> fast.read(location, folder, 0, 0)), "chunk " + i);
                if ("unreadable".equals(expected)) unreadable++;
            }
            assertTrue(unreadable > 100 && unreadable < 900, "the test needs both kinds, had " + unreadable);
        }
    }

    /** One chunk of stone up to y 63, with a rail on one block and a hole that is one block deep. */
    @Test void drawsWhatIsOnTop() throws IOException { drawsWhatIsOnTop(true); }

    /** Old chunks that a newer version has only loaded in part have blocks but no heights. */
    @Test void findsTheSurfaceWithoutSavedHeights() throws IOException { drawsWhatIsOnTop(false); }

    private void drawsWhatIsOnTop(boolean savedHeights) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(bytes);
        o.writeByte(10); o.writeUTF("");
        o.writeByte(3); o.writeUTF("yPos"); o.writeInt(-4);
        o.writeByte(9); o.writeUTF("sections"); o.writeByte(10); o.writeInt(2);
        for (int y = 3; y <= 4; y++) {
            o.writeByte(1); o.writeUTF("Y"); o.writeByte(y);
            o.writeByte(10); o.writeUTF("block_states");
            o.writeByte(9); o.writeUTF("palette"); o.writeByte(8); o.writeInt(y == 3 ? 1 : 2);
            o.writeUTF(y == 3 ? "minecraft:stone" : "minecraft:air");
            if (y == 4) {
                o.writeUTF("minecraft:rail");
                o.writeByte(12); o.writeUTF("data"); o.writeInt(256);
                for (int i = 0; i < 256; i++) o.writeLong(i == 2 ? 1L << 5 * 4 : 0);   // x 5, z 2
            }
            o.writeByte(0); o.writeByte(0);
        }
        long[] heights = new long[37];
        for (int i = 0; i < 256; i++) heights[i / 7] |= (long) (i == 2 * 16 + 5 ? 129 : i == 8 * 16 + 8 ? 127 : 128) << i % 7 * 9;
        o.writeByte(10); o.writeUTF("Heightmaps");
        o.writeByte(12); o.writeUTF(savedHeights ? "WORLD_SURFACE" : "WORLD_SURFACE_WG"); o.writeInt(37);
        for (long h : heights) o.writeLong(h);
        o.writeByte(0); o.writeByte(0);

        for (int step : new int[] {1, 4, 16}) {
            Path file = folder.resolve("draw" + step + ".mca");
            Terrain terrain = new Terrain(step, name -> name.equals("minecraft:stone") ? 0x808080 : 0);
            try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "rw"); ChunkReader reader = new ChunkReader(terrain)) {
                f.writeInt(bytes.size() + 1);
                f.writeByte(3);
                f.write(bytes.toByteArray());
                f.setLength(4096 * 4);
                reader.open(f);
                reader.read(4, folder, 0, 0);
                reader.draw(0, 0);
            }
            byte[] tile = terrain.tile(0, 0);
            int size = 16 / step, stone = terrain.number("minecraft:stone"), rail = terrain.number("minecraft:rail");
            assertEquals(size * size, tile.length);
            assertEquals(rail, (tile[2 / step * size + 5 / step] & 0xff) >> 2, "a rail shows at " + step);
            assertEquals(step == 16 ? rail : stone, (tile[size * size - 1] & 0xff) >> 2);
            if (step == 1 && savedHeights) {   // the blocks have no hole
                assertEquals(stone << 2 | Terrain.DARK, tile[8 * 16 + 8]);
                assertEquals(stone << 2 | Terrain.LIGHT, tile[9 * 16 + 8]);
                assertEquals(stone << 2 | Terrain.NORMAL, tile[12 * 16 + 8]);
            }
        }
    }

    private interface Read { Object get() throws IOException; }

    private static Object answer(Read r) {
        try {
            Object v = r.get();
            return v instanceof Number ? v : null;
        } catch (IOException | RuntimeException e) {
            return "unreadable";
        }
    }

    private static byte[] chunk(Random random) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(b);
        o.writeByte(10); o.writeUTF("");
        boolean before118 = random.nextInt(8) == 0;
        if (before118) { o.writeByte(10); o.writeUTF("Level"); }
        o.writeByte(8); o.writeUTF("Status"); o.writeUTF(random.nextBoolean() ? "minecraft:full" : "caf\u00e9");
        o.writeByte(4); o.writeUTF("InhabitedTime"); o.writeLong(random.nextInt(20000));
        o.writeByte(9); o.writeUTF("sections"); o.writeByte(10); o.writeInt(3);
        for (int i = 0; i < 3; i++) {
            o.writeByte(1); o.writeUTF("Y"); o.writeByte(i);
            o.writeByte(12); o.writeUTF("data"); o.writeInt(300);
            for (int k = 0; k < 300; k++) o.writeLong(k % 9);
            o.writeByte(7); o.writeUTF("light"); o.writeInt(20); o.write(new byte[20]);
            o.writeByte(11); o.writeUTF("ints"); o.writeInt(2); o.writeInt(5); o.writeInt(6);
            o.writeByte(9); o.writeUTF("empty"); o.writeByte(0); o.writeInt(0);
            o.writeByte(9); o.writeUTF("doubles"); o.writeByte(6); o.writeInt(1); o.writeDouble(1.5);
            o.writeByte(0);
        }
        if (before118) o.writeByte(0);
        o.writeByte(0);
        return b.toByteArray();
    }

    @Test void barFillsAndGoesAway() {
        Set<BossBar> visible = new HashSet<>();
        Audience player = new Audience() {
            @Override public void showBossBar(BossBar bar) { visible.add(bar); }
            @Override public void hideBossBar(BossBar bar) { visible.remove(bar); }
        };
        try (ScanProgress p = ScanProgress.bar(player)) {
            BossBar bar = visible.iterator().next();
            p.accept(0.456);
            assertEquals(0.45f, bar.progress());
            p.accept(1);
            assertEquals(1f, bar.progress());
        }
        assertTrue(visible.isEmpty());
    }

    @Test void linesAreLimited() {
        List<String> out = new ArrayList<>();
        ScanProgress quiet = ScanProgress.lines(out::add, 60_000);
        for (int i = 0; i <= 100; i++) quiet.accept(i / 100.0);
        assertEquals(List.of(), out);
        ScanProgress chatty = ScanProgress.lines(out::add, 0);
        chatty.accept(0.5);
        chatty.accept(1);
        assertEquals(List.of("Scanning chunks: 50%"), out);
    }
}
