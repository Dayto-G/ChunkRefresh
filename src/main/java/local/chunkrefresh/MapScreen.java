package local.chunkrefresh;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import local.chunkrefresh.PreviewMap.Kind;

/**
 * The map in the game as a picture with buttons: what it shows, and what a click on it means. Knows nothing about the
 * server; {@link MapWall} puts it in the world. The map is a square on the left, the buttons are on the right.
 */
final class MapScreen {
    /** In maps of 128 pixels. */
    static final int COLUMNS = 4, ROWS = 3;
    static final int WIDTH = COLUMNS * 128, HEIGHT = ROWS * 128, MAP = 384;
    private static final int[] BRUSHES = {1, 3, 5, 9, 15, 25};
    private static final int MOST_BLOCKS_PER_PIXEL = 64;
    private static final int PANEL = 0x2a2f37, BUTTON = 0x4b515b, OFF = 0x353a42, WHITE = 0xffffff, FAINT = 0x7d838c, DARK = 0x1b1e23;

    private static final String NO_LAND = "NO LAND YET";

    /** The outcome of a scan, for all levels. */
    record Scan(Map<Level, Selection> levels, Set<Long> saved, Terrain terrain) {}

    enum Tool { MOVE, KEEP, RENEW, RESET }

    enum Action { LEVEL, ZOOM_IN, ZOOM_OUT, ME, TOOL, SMALLER, LARGER, UNDO, REDO, CLEAR, LEGEND, CHOOSE, CLOSE }

    /** @param value the level or tool, or else empty */
    record Button(Action action, String value, String label, int x, int y, int width, int height) {
        boolean has(int px, int py) { return px >= x && px < x + width && py >= y && py < y + height; }
    }

    private final List<Button> buttons = new ArrayList<>();
    private Scan scan;
    private Map<Long, Painting.Mark> marks = Map.of();
    private boolean canPaint, canUndo, canRedo;
    private Level level;
    private Tool tool = Tool.MOVE;
    private int brush = 1;
    private int blocksPerPixel;
    private int centerX, centerZ;
    private int playerX, playerZ;
    /** Finer terrain for the part in view, if it has been read. */
    private Terrain detail;
    private final Map<Level, Map<Kind, Integer>> counts = new EnumMap<>(Level.class);
    private boolean legend = true;
    /** Whether some saved chunks have no land to show. */
    private boolean stripes;
    /** How far the legend reaches, from the lower left corner of the map. */
    private int legendWidth, legendHeight;
    /** Whether the brush painted since it was picked. Until then the map says how to do that. */
    private boolean brushUsed;
    /** The chunk where the brush was last, {x, z}, or null if it is not painting. */
    private int[] brushWas;

    MapScreen(Scan scan, Level level, int x, int z) {
        centerX = playerX = x;
        centerZ = playerZ = z;
        blocksPerPixel = 4;
        show(scan, level);
    }

    /** Starts to show another scan. */
    void show(Scan now, Level wanted) {
        scan = now;
        detail = null;
        brushWas = null;
        counts.clear();
        stripes = scan.terrain != null && scan.saved.stream().anyMatch(k -> scan.terrain.tile(Chunks.x(k), Chunks.z(k)) == null);
        level = scan.levels.containsKey(wanted) ? wanted : scan.levels.keySet().iterator().next();
        buttons.clear();
        int x = MAP + 4, w = 120, half = 58, y = 4;
        for (Level l : scan.levels.keySet()) { button(Action.LEVEL, l.name(), l.name(), x, y, w, 20); y += 22; }
        y += 6;
        button(Action.ZOOM_OUT, "", "-", x, y, 36, 22);
        button(Action.ME, "", "ME", x + 42, y, 36, 22);
        button(Action.ZOOM_IN, "", "+", x + 84, y, 36, 22);
        y += 30;
        button(Action.TOOL, Tool.MOVE.name(), "MOVE", x, y, half, 20);
        button(Action.TOOL, Tool.RESET.name(), "RESET", x + 62, y, half, 20);
        button(Action.TOOL, Tool.KEEP.name(), "KEEP", x, y + 22, half, 20);
        button(Action.TOOL, Tool.RENEW.name(), "RENEW", x + 62, y + 22, half, 20);
        y += 46;
        button(Action.SMALLER, "", "-", x, y, 36, 20);
        button(Action.LARGER, "", "+", x + 84, y, 36, 20);
        y += 26;
        button(Action.UNDO, "", "UNDO", x, y, half, 20);
        button(Action.REDO, "", "REDO", x + 62, y, half, 20);
        button(Action.CLEAR, "", "CLEAR ALL", x, y + 22, w, 20);
        button(Action.LEGEND, "", "LEGEND", x, y + 46, w, 20);
        button(Action.CHOOSE, "", "CHOOSE", x, HEIGHT - 58, w, 30);
        button(Action.CLOSE, "", "CLOSE", x, HEIGHT - 24, w, 20);
    }

    private void button(Action a, String value, String label, int x, int y, int w, int h) { buttons.add(new Button(a, value, label, x, y, w, h)); }

    /** @param possible whether the preview can still be confirmed, so that painting makes sense */
    void painted(Map<Long, Painting.Mark> now, boolean possible, boolean undo, boolean redo) {
        marks = now;
        canPaint = possible;
        canUndo = undo;
        canRedo = redo;
    }

    void player(int x, int z) { playerX = x; playerZ = z; }

    void detail(Terrain finer) { detail = finer; }

    Level level() { return level; }

    void level(Level l) { level = l; }

    Tool tool() { return tool; }

    void tool(Tool t) {
        tool = t;
        brushUsed = false;
    }

    /** Whether a brush is picked that can paint now. */
    boolean canBrush() { return tool != Tool.MOVE && canPaint; }

    int brush() { return BRUSHES[brush]; }

    void resize(int steps) { brush = Math.clamp(brush + steps, 0, BRUSHES.length - 1); }

    int blocksPerPixel() { return blocksPerPixel; }

    Selection selection() { return scan.levels.get(level).with(marks); }

    boolean saved(long chunk) { return scan.saved.contains(chunk); }

    Button buttonAt(int x, int y) { return buttons.stream().filter(b -> b.has(x, y)).findFirst().orElse(null); }

    boolean legend() { return legend; }

    void legend(boolean show) { legend = show; }

    /** Whether the land can be seen here, and not a button or the legend. */
    boolean onLand(int x, int y) { return onMap(x, y) && !(legend && x < legendWidth && y >= HEIGHT - legendHeight); }

    /** Lets the next part of a stroke start anew, without a line from where the brush was. */
    void liftBrush() { brushWas = null; }

    static boolean onMap(int x, int y) { return x >= 0 && x < MAP && y >= 0 && y < HEIGHT; }

    void center(int x, int z) { centerX = x; centerZ = z; brushWas = null; }

    /** Zooms and keeps the place under the given pixel where it is. */
    boolean zoom(boolean in, int px, int py) {
        int next = in ? blocksPerPixel / 2 : blocksPerPixel * 2;
        if (next < 1 || next > MOST_BLOCKS_PER_PIXEL) return false;
        int x = blockX(px), z = blockZ(py);
        blocksPerPixel = next;
        center(x - (px - MAP / 2) * next, z - (py - HEIGHT / 2) * next);
        return true;
    }

    // The corner is at the edge of a chunk, so that every chunk is as many pixels wide as the next.
    private int left() { return corner(centerX - MAP / 2 * blocksPerPixel); }

    private int top() { return corner(centerZ - HEIGHT / 2 * blocksPerPixel); }

    private int corner(int block) {
        int unit = Math.max(16, blocksPerPixel);
        return Math.floorDiv(block, unit) * unit;
    }

    int blockX(int px) { return left() + px * blocksPerPixel; }

    int blockZ(int py) { return top() + py * blocksPerPixel; }

    /** The chunks in view, {x0, z0, x1, z1}, both ends included. */
    int[] area() { return new int[] {left() >> 4, top() >> 4, blockX(MAP - 1) >> 4, blockZ(HEIGHT - 1) >> 4}; }

    /** The chunks under the brush, whether saved or not. */
    Set<Long> brushAt(int px, int py) {
        Set<Long> out = new HashSet<>();
        brush(blockX(px) >> 4, blockZ(py) >> 4, out);
        return out;
    }

    private void brush(int cx, int cz, Collection<Long> out) {
        int r = brush() / 2;
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++) if (dx * dx + dz * dz <= r * r + r) addPixel(cx + dx, cz + dz, out);
    }

    /** How many chunks wide a pixel is, or 1 if a chunk is at least a pixel. */
    private int chunksPerPixel() { return Math.max(1, blocksPerPixel / 16); }

    /** Adds all chunks that share a pixel with this one. Painting a part of them would look as if it were all of them. */
    private void addPixel(int cx, int cz, Collection<Long> out) {
        int step = chunksPerPixel(), x = Math.floorDiv(cx, step) * step, z = Math.floorDiv(cz, step) * step;
        for (int i = 0; i < step * step; i++) out.add(Chunks.key(x + i % step, z + i / step));
    }

    /**
     * The chunks that the brush passes on its way to a pixel, without gaps, however far the crosshair moved.
     *
     * @param goOn whether the brush was already painting; otherwise it starts here
     */
    Set<Long> brushTo(int px, int py, boolean goOn) {
        brushUsed = true;
        int step = chunksPerPixel(), cx = Math.floorDiv(blockX(px) >> 4, step), cz = Math.floorDiv(blockZ(py) >> 4, step);
        int[] from = goOn && brushWas != null ? brushWas : new int[] {cx, cz};
        brushWas = new int[] {cx, cz};
        int steps = Math.max(1, Math.max(Math.abs(cx - from[0]), Math.abs(cz - from[1])));
        Set<Long> out = new HashSet<>();
        for (int i = 0; i <= steps; i++) {
            int x = from[0] + Math.round((cx - from[0]) * i / (float) steps), z = from[1] + Math.round((cz - from[1]) * i / (float) steps);
            brush(x * step, z * step, out);
        }
        return out;
    }

    /** {renewed, stays} for the level on show, with what was painted. */
    long[] counts() {
        long[] n = new long[2];
        kinds().forEach((kind, chunks) -> n[kind.stays() ? 1 : 0] += chunks);
        return n;
    }

    /** How many chunks there are of each kind on the whole map, for the level on show and with what was painted. */
    Map<Kind, Integer> kinds() {
        Map<Kind, Integer> n = new EnumMap<>(counts.computeIfAbsent(level, l -> {
            Selection s = scan.levels.get(l).with(Map.of());
            Map<Kind, Integer> c = new EnumMap<>(Kind.class);
            for (long k : scan.saved) c.merge(s.kind(Chunks.x(k), Chunks.z(k)), 1, Integer::sum);
            return c;
        }));
        Selection s = selection();
        for (long k : marks.keySet()) {
            if (!saved(k)) continue;
            n.merge(s.byLevel(Chunks.x(k), Chunks.z(k)), -1, Integer::sum);
            n.merge(s.kind(Chunks.x(k), Chunks.z(k)), 1, Integer::sum);
        }
        n.values().removeIf(chunks -> chunks == 0);
        return n;
    }

    /** Everything but the outline of the brush, row by row. */
    int[] draw() {
        int[] out = new int[WIDTH * HEIGHT];
        Arrays.fill(out, PreviewMap.NOTHING);
        Selection s = selection();
        if (blocksPerPixel < 16) drawChunks(out, s);
        else drawFar(out, s);
        for (int i = -6; i <= 6; i++)   // where the player is
            for (int j = -1; j <= 1; j++) {
                int px = Math.floorDiv(playerX - left(), blocksPerPixel), py = Math.floorDiv(playerZ - top(), blocksPerPixel);
                int color = j == 0 && Math.abs(i) < 6 ? WHITE : 0;
                if (j == 0 || Math.abs(i) > 1) { onMap(out, px + i, py + j, color); onMap(out, px + j, py + i, color); }
            }
        text(out, blockX(MAP / 2) + " " + blockZ(HEIGHT / 2), 6, 6, WHITE);

        fill(out, MAP, 0, WIDTH - MAP, HEIGHT, PANEL);
        for (Button b : buttons) drawButton(out, b);
        Button size = buttons.stream().filter(b -> b.action == Action.SMALLER).findFirst().orElseThrow();
        String chunks = String.valueOf(brush());
        text(out, chunks, MAP + 64 - chunks.length() * 6, size.y + 3, WHITE);
        if (legend) drawLegend(out);
        if (canBrush() && !brushUsed) drawBrushHelp(out);
        long[] n = counts();
        text(out, brief(n[0]) + " NEW", MAP + 6, HEIGHT - 94, 0xff6b5c);
        text(out, brief(n[1]) + " STAY", MAP + 6, HEIGHT - 76, 0x5fd08a);
        return out;
    }

    /** At most 5 characters, because the panel has room for 10. */
    private static String brief(long n) {
        return n < 100_000 ? String.valueOf(n) : n < 10_000_000 ? n / 1000 + "K" : n / 1_000_000 + "M";
    }

    private void drawBrushHelp(int[] out) {
        String help = "HOLD RIGHT CLICK TO " + tool;
        int width = help.length() * 12 + 18, x = (MAP - width) / 2, y = 28;
        fill(out, x, y, width, 26, WHITE);
        text(out, help, x + 10, y + 6, DARK);
    }

    /** Only the colors that are on the map somewhere, so that it covers little land. */
    private void drawLegend(int[] out) {
        List<Kind> kinds = List.copyOf(kinds().keySet());
        int lines = kinds.size() + (stripes ? 1 : 0);
        int longest = Math.max(stripes ? NO_LAND.length() : 0, kinds.stream().mapToInt(k -> k.brief.length()).max().orElse(0));
        legendWidth = 24 + longest * 12 + 4;
        legendHeight = lines * 18 + 6;
        fill(out, 0, HEIGHT - legendHeight, legendWidth, legendHeight, PANEL);
        int y = HEIGHT - legendHeight + 5;
        for (Kind k : kinds) {
            fill(out, 5, y, 14, 14, k.color);
            text(out, k.brief, 24, y, WHITE);
            y += 18;
        }
        if (!stripes) return;
        for (int j = 0; j < 14; j++) for (int i = 0; i < 14; i++) out[(y + j) * WIDTH + 5 + i] = PreviewMap.empty(Kind.REMOVED, (i + j) / 4 % 2 == 0);
        text(out, NO_LAND, 24, y, WHITE);
    }

    private void drawButton(int[] out, Button b) {
        boolean on = switch (b.action) {
            case UNDO -> canPaint && canUndo;
            case REDO -> canPaint && canRedo;
            case CLEAR -> canPaint && !marks.isEmpty();
            case CHOOSE -> canPaint;
            case ZOOM_IN -> blocksPerPixel > 1;
            case ZOOM_OUT -> blocksPerPixel < MOST_BLOCKS_PER_PIXEL;
            case TOOL -> canPaint || b.value.equals(Tool.MOVE.name());
            default -> true;
        };
        boolean selected = b.action == Action.LEVEL && b.value.equals(level.name())
            || b.action == Action.LEGEND && legend
            || b.action == Action.TOOL && b.value.equals(tool.name());
        int color = b.action == Action.CHOOSE && on ? 0x2e8b57 : !on ? OFF : selected ? WHITE : BUTTON;
        fill(out, b.x, b.y, b.width, b.height, color);
        int text = !on ? FAINT : selected ? DARK : textColor(b);
        text(out, b.label, b.x + (b.width - b.label.length() * 12 + 2) / 2, b.y + (b.height - 14) / 2, text);
    }

    private static int textColor(Button b) {
        if (b.action == Action.LEVEL) return Level.valueOf(b.value).mapColor;
        if (b.value.equals(Tool.KEEP.name())) return Level.CAREFUL.mapColor;
        return b.value.equals(Tool.RENEW.name()) ? Level.FRESH.mapColor : WHITE;
    }

    private void drawChunks(int[] out, Selection s) {
        int size = 16 / blocksPerPixel, thick = size / 8 + 1;
        int[] a = area();
        for (int cz = a[1]; cz <= a[3]; cz++)
            for (int cx = a[0]; cx <= a[2]; cx++) {
                if (!saved(Chunks.key(cx, cz))) continue;
                Kind kind = s.kind(cx, cz);
                int px = (cx - a[0]) * size, py = (cz - a[1]) * size;
                boolean edges = size >= 4 && kind != Kind.REMOVED;
                boolean west = edges && differs(s, cx - 1, cz, kind), east = edges && differs(s, cx + 1, cz, kind);
                boolean north = edges && differs(s, cx, cz - 1, kind), south = edges && differs(s, cx, cz + 1, kind);
                for (int y = 0; y < size; y++)
                    for (int x = 0; x < size; x++) {
                        boolean edge = west && x < thick || east && x >= size - thick || north && y < thick || south && y >= size - thick;
                        int color = edge ? kind.color : pixel(kind, cx * 16 + x * blocksPerPixel, cz * 16 + y * blocksPerPixel, px + x, py + y);
                        onMap(out, px + x, py + y, color);
                    }
            }
    }

    private boolean differs(Selection s, int cx, int cz, Kind kind) { return !saved(Chunks.key(cx, cz)) || s.kind(cx, cz) != kind; }

    /** With several chunks in a pixel, one that stays goes first, or small bases would vanish. */
    private void drawFar(int[] out, Selection s) {
        int step = chunksPerPixel();
        for (int py = 0; py < HEIGHT; py++)
            for (int px = 0; px < MAP; px++) {
                int cx = blockX(px) >> 4, cz = blockZ(py) >> 4;
                Kind best = null;
                int x = 0, z = 0;
                for (int i = 0; i < step * step; i++) {
                    int x1 = cx + i % step, z1 = cz + i / step;
                    if (!saved(Chunks.key(x1, z1))) continue;
                    Kind k = s.kind(x1, z1);
                    if (best != null && k.ordinal() <= best.ordinal()) continue;
                    best = k;
                    x = x1;
                    z = z1;
                }
                if (best == null) continue;
                int color = pixel(best, x * 16, z * 16, px, py);
                out[py * WIDTH + px] = best.stays() ? PreviewMap.mix(color, best.color, 50) : color;   // too small for an outline
            }
    }

    private int pixel(Kind kind, int x, int z, int px, int py) {
        int land = -1;
        if (detail != null) land = land(detail, x, z);
        if (land < 0 && scan.terrain != null) land = land(scan.terrain, x, z);
        return land < 0 ? PreviewMap.empty(kind, (px + py) / 4 % 2 == 0) : PreviewMap.tint(kind, land);
    }

    private int land(Terrain terrain, int x, int z) {
        byte[] tile = terrain.tile(x >> 4, z >> 4);
        if (tile == null) return -1;
        int per = terrain.blocksPerPixel(), row = 16 / per, n = Math.clamp(blocksPerPixel / per, 1, row);
        int red = 0, green = 0, blue = 0, seen = 0;
        for (int j = 0; j < n; j++)
            for (int i = 0; i < n; i++) {
                byte p = tile[Math.min(row - 1, (z & 15) / per + j) * row + Math.min(row - 1, (x & 15) / per + i)];
                if ((p & 0xff) < 4) continue;
                int rgb = terrain.rgb(p);
                red += rgb >> 16;
                green += rgb >> 8 & 255;
                blue += rgb & 255;
                seen++;
            }
        return seen == 0 ? -1 : red / seen << 16 | green / seen << 8 | blue / seen;
    }

    /** Adds the outline of the brush to a copy of a picture. */
    int[] withBrush(int[] picture, int px, int py) {
        if (!canBrush() || !onLand(px, py)) return picture;
        int[] out = picture.clone();
        int x0 = left() >> 4, z0 = top() >> 4;
        Set<Long> under = brushAt(px, py);
        if (blocksPerPixel >= 16) {
            for (long k : under) onLand(out, (Chunks.x(k) - x0) * 16 / blocksPerPixel, (Chunks.z(k) - z0) * 16 / blocksPerPixel, WHITE);
            return out;
        }
        int size = 16 / blocksPerPixel;
        for (long k : under) {
            int cx = Chunks.x(k), cz = Chunks.z(k), x = (cx - x0) * size, y = (cz - z0) * size;
            for (int i = 0; i < size; i++) {
                if (!under.contains(Chunks.key(cx - 1, cz))) onLand(out, x, y + i, WHITE);
                if (!under.contains(Chunks.key(cx + 1, cz))) onLand(out, x + size - 1, y + i, WHITE);
                if (!under.contains(Chunks.key(cx, cz - 1))) onLand(out, x + i, y, WHITE);
                if (!under.contains(Chunks.key(cx, cz + 1))) onLand(out, x + i, y + size - 1, WHITE);
            }
        }
        return out;
    }

    /** What the crosshair points at, in words. */
    String describe(int px, int py) {
        if (!onMap(px, py)) {
            Button b = buttonAt(px, py);
            return b == null ? "" : switch (b.action) {
                case LEVEL -> Level.valueOf(b.value).describe();
                case ZOOM_IN -> "Zoom in. The mouse wheel does this too";
                case ZOOM_OUT -> "Zoom out. The mouse wheel does this too";
                case ME -> "Go to where you stand";
                case TOOL -> switch (Tool.valueOf(b.value)) {
                    case MOVE -> "Move: click a place to put it in the middle";
                    case KEEP -> "Keep brush: hold right click on the map. That land stays";
                    case RENEW -> "Renew brush: hold right click on the map. That land becomes new, also builds and lit places";
                    case RESET -> "Reset brush: hold right click on the map. That takes your paint away";
                };
                case SMALLER -> "Smaller brush. Now " + brush() + " chunks wide";
                case LARGER -> "Larger brush. Now " + brush() + " chunks wide";
                case UNDO -> "Undo the last brush stroke";
                case REDO -> "Do the brush stroke again";
                case CLEAR -> "Take all paint away. Undo brings it back";
                case LEGEND -> legend ? "Hide what the colors mean" : "Show what the colors mean";
                case CHOOSE -> "Choose " + level + ". You are asked if you are sure";
                case CLOSE -> "Close the map. Your paint is saved";
            };
        }
        if (!onLand(px, py)) return "What the colors mean. Press LEGEND to hide this";
        int x = blockX(px), z = blockZ(py);
        String place = x + ", " + z + ": ";
        if (!saved(Chunks.key(x >> 4, z >> 4))) return place + "nobody has been here";
        Kind kind = selection().kind(x >> 4, z >> 4);
        return place + kind.label.toLowerCase(Locale.ROOT).replace("removed and generated again", "becomes new land")
            .replace("kept: ", "stays, ").replace("removed: ", "becomes new land, ");
    }

    /** What does not fit on the right is left out, or it would come back on the left. */
    private static void fill(int[] out, int x, int y, int w, int h, int color) {
        for (int j = y; j < y + h; j++) Arrays.fill(out, j * WIDTH + Math.min(x, WIDTH), j * WIDTH + Math.min(x + w, WIDTH), color);
    }

    private static void onMap(int[] out, int x, int y, int color) { if (onMap(x, y)) out[y * WIDTH + x] = color; }

    private void onLand(int[] out, int x, int y, int color) { if (onLand(x, y)) out[y * WIDTH + x] = color; }

    private static void text(int[] out, String s, int x, int y, int color) {
        PreviewMap.letters(s, (column, row) -> fill(out, x + column * 2, y + row * 2, 2, 2, color));
    }
}
