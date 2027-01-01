package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import local.chunkrefresh.Painting.Mark;
import local.chunkrefresh.PreviewMap.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MapScreenTest {
    @TempDir Path folder;

    private static final long FAR = Chunks.key(40, 40), BASE = Chunks.key(50, -50), BESIDE = Chunks.key(51, -50), PLAYER = Chunks.key(-60, 7);

    /** 100 blocks around 0, 0 stay, and so do a base with a chunk around it, and the place of a player. */
    private static Selection selection(Map<Long, Mark> marks) {
        return new Selection(new double[][] {{0, 0}, {5000, 5000, 20}}, 100, new Selection.Found(
            Map.of(BASE, Kind.BUILT, BESIDE, Kind.BUILT, PLAYER, Kind.PLAYER), Set.of(BASE, PLAYER), Set.of(PLAYER)), marks);
    }

    private static Kind kind(long chunk, Mark mark) { return selection(mark == null ? Map.of() : Map.of(chunk, mark)).kind((int) (chunk >> 32), (int) chunk); }

    @Test void theRenewBrushSparesWhatPlayersMade() {
        long near = Chunks.key(0, 0), listed = Chunks.key(312, 312);
        assertEquals(List.of(Kind.NEAR, Kind.LISTED, Kind.REMOVED, Kind.BUILT, Kind.BUILT, Kind.PLAYER),
            java.util.stream.Stream.of(near, listed, FAR, BASE, BESIDE, PLAYER).map(k -> kind(k, null)).toList());
        assertEquals(List.of(Kind.NEAR, Kind.LISTED, Kind.REMOVED, Kind.BUILT, Kind.ERASED, Kind.PLAYER),
            java.util.stream.Stream.of(near, listed, FAR, BASE, BESIDE, PLAYER).map(k -> kind(k, Mark.RENEW)).toList());
        assertEquals(List.of(Kind.ERASED, Kind.ERASED, Kind.REMOVED, Kind.ERASED, Kind.ERASED, Kind.PLAYER),
            java.util.stream.Stream.of(near, listed, FAR, BASE, BESIDE, PLAYER).map(k -> kind(k, Mark.RENEW_ALL)).toList());
        assertEquals(Kind.PAINTED, kind(FAR, Mark.KEEP));
    }

    @Test void undoTakesBackWholeStrokes() throws IOException {
        Painting p = new Painting();
        assertTrue(p.paint(List.of(1L, 2L), Mark.KEEP, true));
        assertTrue(p.paint(List.of(2L, 3L), Mark.KEEP, false));
        assertFalse(p.paint(List.of(2L, 3L), Mark.KEEP, true), "nothing new");
        assertTrue(p.paint(List.of(3L, 4L), Mark.RENEW, true));
        assertTrue(p.paint(List.of(3L), Mark.RENEW_ALL, false));
        Map<Long, Mark> all = Map.of(1L, Mark.KEEP, 2L, Mark.KEEP, 3L, Mark.RENEW_ALL, 4L, Mark.RENEW), first = Map.of(1L, Mark.KEEP, 2L, Mark.KEEP, 3L, Mark.KEEP);
        assertEquals(all, p.marks());
        assertTrue(p.undo());
        assertEquals(first, p.marks());
        assertTrue(p.undo());
        assertEquals(Map.of(), p.marks());
        assertFalse(p.undo());
        assertTrue(p.redo() && p.redo());
        assertFalse(p.redo());
        assertEquals(all, p.marks());
        p.undo();
        p.paint(List.of(1L), null, true);
        assertFalse(p.canRedo(), "a new stroke forgets what was undone");

        Path file = folder.resolve("painted.txt");
        p.save(file);
        Painting again = new Painting();
        again.load(file);
        assertEquals(Map.of(2L, Mark.KEEP, 3L, Mark.KEEP), again.marks());
        assertEquals(Map.of(PLAYER, Mark.RENEW), Painting.parse("-60,7,RENEW"));
        assertThrows(IOException.class, () -> Painting.parse("1,2,NO"));
    }

    private static MapScreen screen() {
        Map<Level, Selection> levels = new LinkedHashMap<>();
        for (Level l : Level.STANDARD) levels.put(l, selection(Map.of()));
        Set<Long> saved = new HashSet<>();
        for (int x = -70; x < 70; x++) for (int z = -70; z < 70; z++) saved.add(Chunks.key(x, z));
        return new MapScreen(new MapScreen.Scan(levels, saved, new Terrain(16, n -> 0)), Level.BALANCED, 0, 0);
    }

    @Test void zoomingKeepsThePlaceUnderTheCrosshair() {
        MapScreen s = screen();
        for (int i = 0; i < 12; i++) {
            int x = s.blockX(300), z = s.blockZ(70), before = s.blocksPerPixel();
            boolean in = i < 2 || i > 8;
            if (!s.zoom(in, 300, 70)) continue;
            int unit = Math.max(16, Math.max(before, s.blocksPerPixel()));
            assertTrue(Math.abs(s.blockX(300) - x) <= unit && Math.abs(s.blockZ(70) - z) <= unit, "step " + i);
        }
    }

    @Test void strokesHaveNoGapsAndDoNotJump() {
        MapScreen s = screen();
        while (s.zoom(false, 192, 192)) { }
        for (int i = 0; i < 7; i++) {
            s.resize(-9);   // one chunk
            int step = Math.max(1, s.blocksPerPixel() / 16), pixel = step * step;   // in chunks
            assertEquals(pixel, s.brushTo(20, 30, true).size(), "nothing to go on from");
            Set<Long> line = s.brushTo(310, 200, true);
            assertTrue(line.containsAll(s.brushAt(20, 30)) && line.containsAll(s.brushAt(310, 200)));
            for (long k : line) {
                long beside = line.stream().filter(o -> o != k && Math.abs((o >> 32) - (k >> 32)) <= 1 && Math.abs((int) (long) o - (int) k) <= 1).count();
                assertTrue(line.size() == 1 || beside >= 1, "gap at zoom " + s.blocksPerPixel());
            }
            assertEquals((s.blockX(310) >> 4) - (s.blockX(20) >> 4) + step, line.size() / step);
            assertEquals(pixel, s.brushTo(20, 30, false).size(), "a new stroke");
            s.zoom(true, 192, 192);
        }
        s.brushTo(20, 30, false);
        s.center(5000, 5000);
        assertEquals(1, s.brushTo(310, 200, true).size(), "no line across the map after moving it");
    }

    /** Else the whole pixel gets the color of land that stays, while a part of it goes. */
    @Test void paintsAllChunksOfAPixel() {
        MapScreen s = screen();
        while (s.zoom(false, 192, 192)) { }
        s.resize(-9);
        int step = s.blocksPerPixel() / 16, x = s.blockX(200) >> 4, z = s.blockZ(200) >> 4;
        Set<Long> painted = s.brushTo(200, 200, false);
        for (int i = 0; i < step * step; i++) assertTrue(painted.contains(Chunks.key(x + i % step, z + i / step)));
        assertEquals(step * step, painted.size());
    }

    @Test void countsFollowThePaint() {
        MapScreen s = screen();
        long[] before = s.counts();
        assertEquals(140 * 140, before[0] + before[1]);
        s.painted(Map.of(FAR, Mark.KEEP, BASE, Mark.RENEW, BESIDE, Mark.RENEW, Chunks.key(41, 40), Mark.KEEP, Chunks.key(500, 0), Mark.KEEP), true, true, false);
        assertArrayEquals(new long[] {before[0] - 1, before[1] + 1}, s.counts());
    }

    @Test void largeNumbersFitOnThePanel() {
        Set<Long> saved = new HashSet<>();
        for (int i = 0; i < 100_000; i++) saved.add(Chunks.key(i % 1000, 10_000 + i / 1000));   // not in view
        Selection all = new Selection(new double[][] {{0, 0}}, 1_000_000, new Selection.Found(Map.of(), Set.of(), Set.of()), Map.of());
        int[] shown = new MapScreen(new MapScreen.Scan(Map.of(Level.BALANCED, all), saved, null), Level.BALANCED, 0, 0).draw();
        int green = 0;
        for (int i = 0; i < shown.length; i++) {
            if (shown[i] != 0x5fd08a) continue;
            green++;
            int x = i % MapScreen.WIDTH;
            assertTrue(x > MapScreen.MAP && x < MapScreen.WIDTH - 2, "a letter at " + x);
        }
        assertTrue(green > 0);
    }

    @Test void theLegendHasOnlyWhatIsOnTheMap() {
        MapScreen s = screen();
        assertEquals(Set.of(Kind.REMOVED, Kind.NEAR, Kind.BUILT, Kind.PLAYER), s.kinds().keySet());
        s.painted(Map.of(FAR, Mark.KEEP, BASE, Mark.RENEW_ALL, BESIDE, Mark.RENEW), true, true, false);
        assertEquals(Map.of(Kind.PAINTED, 1, Kind.ERASED, 2, Kind.PLAYER, 1), s.kinds().entrySet().stream()
            .filter(e -> e.getKey() != Kind.REMOVED && e.getKey() != Kind.NEAR).collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));

        int[] shown = s.draw();
        assertFalse(s.onLand(3, MapScreen.HEIGHT - 3));
        assertTrue(s.onLand(300, MapScreen.HEIGHT - 3) && s.onLand(3, 200));
        s.tool(MapScreen.Tool.KEEP);
        assertSame(shown, s.withBrush(shown, 3, MapScreen.HEIGHT - 3), "no brush on the legend");
        s.legend(false);
        s.draw();
        assertTrue(s.onLand(3, MapScreen.HEIGHT - 3));
        for (Kind k : Kind.values()) assertTrue(k.brief.length() <= 16, k.brief);
    }

    @Test void aBrushSaysHowToPaintUntilItIsUsed() {
        MapScreen s = screen();
        s.painted(Map.of(), true, false, false);
        int[] plain = s.draw();
        s.tool(MapScreen.Tool.RENEW);
        assertFalse(sameLand(plain, s.draw()));
        s.brushTo(200, 200, false);
        assertTrue(sameLand(plain, s.draw()));
        s.tool(MapScreen.Tool.KEEP);
        assertFalse(sameLand(plain, s.draw()), "again for the next brush");
        s.painted(Map.of(), false, false, false);
        assertTrue(sameLand(plain, s.draw()), "nothing to paint");
    }

    private static boolean sameLand(int[] a, int[] b) {
        for (int i = 0; i < a.length; i++) if (i % MapScreen.WIDTH < MapScreen.MAP && a[i] != b[i]) return false;
        return true;
    }

    @Test void everyButtonIsOnThePanelAndSeparate() {
        MapScreen s = screen();
        for (int y = 0; y < MapScreen.HEIGHT; y++)
            for (int x = 0; x < MapScreen.WIDTH; x++) assertFalse(MapScreen.onMap(x, y) && s.buttonAt(x, y) != null);
        Set<MapScreen.Button> found = new HashSet<>();
        for (int y = 0; y < MapScreen.HEIGHT; y++) for (int x = 0; x < MapScreen.WIDTH; x++) if (s.buttonAt(x, y) != null) found.add(s.buttonAt(x, y));
        assertEquals(3 + 3 + 4 + 2 + 3 + 1 + 2, found.size());
        for (int zoom = 0; zoom < 8; zoom++) {
            for (int y = 0; y < MapScreen.HEIGHT; y += 7) for (int x = 0; x < MapScreen.WIDTH; x += 7) assertNotNull(s.describe(x, y));
            assertEquals(MapScreen.WIDTH * MapScreen.HEIGHT, s.draw().length);
            s.zoom(zoom > 1, 0, 0);
        }
    }

    @Test void theCrosshairHitsTheRightPixelInEveryDirection() {
        for (int[] f : new int[][] {{0, -1}, {1, 0}, {0, 1}, {-1, 0}}) {
            double x = -7.3, y = 65.62, z = 12.8;
            MapWall.Place p = MapWall.Place.before(x, y, z, f[0], f[1]);
            for (int column = 0; column < 4; column++)
                for (int row = 0; row < 3; row++) {
                    int[] b = p.block(column, row, 0);
                    // The middle of the map in this block, which hangs against the far side.
                    double tx = b[0] + 0.5 + f[0] * 7 / 16.0, ty = b[1] + 0.5, tz = b[2] + 0.5 + f[1] * 7 / 16.0;
                    int[] at = p.aim(x, y, z, tx - x, ty - y, tz - z);
                    assertNotNull(at);
                    assertEquals(column * 128 + 64, at[0], 1);
                    assertEquals(row * 128 + 64, at[1], 1);
                    double distance = (tx - x) * f[0] + (tz - z) * f[1];
                    assertTrue(distance > 1.9 && distance < 3, "distance " + distance);
                }
            assertNull(p.aim(x, y, z, -f[0], 0, -f[1]), "behind");
            assertNull(p.aim(x, y, z, f[0], 2, f[1]), "above");
        }
    }
}
