package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class PreviewMapTest {
    @TempDir Path folder;

    @Test void everyChunkGetsItsColorAtTheRightPlace() throws IOException {
        PreviewMap map = new PreviewMap(null, "test");
        for (int x = -50; x < 50; x++) for (int z = -30; z < 30; z++) map.add(x, z, PreviewMap.Kind.REMOVED);
        map.add(-49, 20, PreviewMap.Kind.PORTAL);
        Path file = folder.resolve("map.png");
        map.save(file);
        BufferedImage image = ImageIO.read(file.toFile());
        int size = 16;   // a pixel per block
        assertEquals(PreviewMap.Kind.PORTAL.color, image.getRGB(110 + size + 5, 34 + 50 * size + 5) & 0xffffff);
        assertEquals(PreviewMap.Kind.REMOVED.color, image.getRGB(110 + 2 * size + 5, 34 + 50 * size + 5) & 0xffffff);
    }

    @Test void chunksWithoutLandGetStripes() throws IOException {
        PreviewMap map = new PreviewMap(new Terrain(1, name -> 0), "test");
        map.add(0, 0, PreviewMap.Kind.REMOVED);
        Path file = folder.resolve("map.png");
        map.save(file);
        BufferedImage image = ImageIO.read(file.toFile());
        java.util.Set<Integer> colors = new java.util.HashSet<>();
        for (int i = 1; i < 16; i++) colors.add(image.getRGB(110 + i, 34 + 5) & 0xffffff);
        assertEquals(2, colors.size());
        assertFalse(colors.contains(PreviewMap.Kind.REMOVED.color));
    }

    @Test void hugeWorldsStaySmallAndKeepRareChunksVisible() throws IOException {
        PreviewMap map = new PreviewMap(null, "test");
        map.add(-1_800_000, -1_800_000, PreviewMap.Kind.NEAR);
        map.add(1_800_000, 1_800_000, PreviewMap.Kind.REMOVED);
        map.add(1_799_999, 1_800_000, PreviewMap.Kind.BUILT);
        map.add(1_799_998, 1_800_000, PreviewMap.Kind.REMOVED);
        Path file = folder.resolve("map.png");
        map.save(file);
        BufferedImage image = ImageIO.read(file.toFile());
        assertTrue(image.getWidth() <= 4400 && image.getHeight() <= 4500);
        assertEquals(PreviewMap.Kind.BUILT.color, image.getRGB(220 + 3_600_000 / 901, 68 + 3_600_000 / 901) & 0xffffff);
    }

    @Test void emptyWorldWritesNothing() throws IOException {
        Path file = folder.resolve("map.png");
        new PreviewMap(null, "test").save(file);
        assertFalse(Files.exists(file));
    }
}
