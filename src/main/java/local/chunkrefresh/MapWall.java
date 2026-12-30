package local.chunkrefresh;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.awt.Color;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import local.chunkrefresh.MapScreen.Action;
import local.chunkrefresh.MapScreen.Tool;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.GlowItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapPalette;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;

/**
 * Shows a {@link MapScreen} to a player as a wall of maps in the air, which only that player sees, and passes on what they
 * do with it. The crosshair is the mouse. Everything here runs on the main thread, except reading the terrain.
 */
final class MapWall implements Listener {
    /** What the screens need from the plugin. */
    interface Host {
        /** The last preview, or null. */
        MapScreen.Scan scan();

        /** Whether the last preview can still be confirmed. */
        boolean canConfirm();

        Painting painting();

        /** Reads the terrain of the chunks {x0, z0, x1, z1} from disk. Called from another thread. */
        Terrain read(int[] area, int blocksPerPixel) throws IOException;

        /** Asks the player if they are sure, and goes on from there. */
        void choose(Player player, Level level);
    }

    private static final int TILES = MapScreen.COLUMNS * MapScreen.ROWS;
    /** While a player holds the right button, clicks come every 4 ticks. */
    private static final int SAME_HOLD = 7;
    private static final double FURTHEST = 8;
    /** Maps with this center are ours. It is outside the world, so no player can make one. */
    private static final int OWN_CENTER = 1_234_567_890;

    private final ChunkRefresh plugin;
    private final Host host;
    private final Map<UUID, Wall> walls = new HashMap<>();
    /** Who hid the legend. It stays hidden for them until the server stops. */
    private final Set<UUID> withoutLegend = new HashSet<>();
    private final Map<Integer, Byte> palette = new HashMap<>();
    private List<MapView> views;
    private int tick;
    private boolean unsaved;
    /** Whose brush made the last stroke, as long as that can go on. */
    private Wall painter;

    MapWall(ChunkRefresh plugin, Host host) {
        this.plugin = plugin;
        this.host = host;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
    }

    /** Where a wall is. Directions are whole blocks: forward is where the player looked, right is to their right. */
    record Place(int forwardX, int forwardZ, int left, int top, int depth) {
        /** @param x the position of the player */
        static Place before(double x, double eyeY, double z, int forwardX, int forwardZ) {
            double along = x * forwardX + z * forwardZ, across = x * -forwardZ + z * forwardX;
            return new Place(forwardX, forwardZ, (int) Math.round(across - MapScreen.COLUMNS / 2.0),
                (int) Math.floor(eyeY) + 2, (int) Math.floor(along) + 2);
        }

        /** The block, {x, y, z}, that is some steps closer to the player than the map in this column and row. */
        int[] block(int column, int row, int closer) {
            int along = depth - closer, across = left + column;
            // A block that runs from 3 to 4 to the east runs from -4 to -3 to the west.
            int x = forwardX != 0 ? (forwardX > 0 ? along : -along - 1) : (-forwardZ > 0 ? across : -across - 1);
            int z = forwardZ != 0 ? (forwardZ > 0 ? along : -along - 1) : (forwardX > 0 ? across : -across - 1);
            return new int[] {x, top - 1 - row, z};
        }

        /** The pixel, {x, y}, that someone looks at, or null if they do not look at the wall. */
        int[] aim(double x, double y, double z, double dx, double dy, double dz) {
            double speed = dx * forwardX + dz * forwardZ;
            if (speed <= 0.001) return null;
            double t = (depth + 15 / 16.0 - (x * forwardX + z * forwardZ)) / speed;
            if (t < 0 || t > FURTHEST) return null;
            double across = (x + dx * t) * -forwardZ + (z + dz * t) * forwardX;
            int px = (int) Math.floor((across - left) * 128), py = (int) Math.floor((top - (y + dy * t)) * 128);
            return px < 0 || py < 0 || px >= MapScreen.WIDTH || py >= MapScreen.HEIGHT ? null : new int[] {px, py};
        }
    }

    private static final class Wall {
        final Player player;
        final Location from;
        final Place place;
        final MapScreen screen;
        final List<Entity> frames = new ArrayList<>();
        final byte[][] tiles = new byte[TILES][128 * 128];
        int[] picture;
        int[] aim;
        /** The chunk under the brush when it was last drawn. */
        long drawnAt = Long.MIN_VALUE;
        int lastRight = -100;
        /** Whether the next paint starts at the crosshair, even if the button stayed down. */
        boolean releasedBrush = true;
        String hint = "";
        int hintUntil;
        int reading;

        Wall(Player player, Place place, MapScreen screen) {
            this.player = player;
            this.place = place;
            this.screen = screen;
            from = player.getLocation();
        }
    }

    /** Opens the map for a player, or moves it if it is open already. */
    void open(Player player, Level level, int x, int z) {
        close(player);
        Place place = null;
        BlockFace ahead = player.getFacing();
        BlockFace[] around = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
        int first = Math.max(0, Arrays.asList(around).indexOf(ahead)), turn = 0;
        for (int t : new int[] {0, 1, 3, 2}) {
            BlockFace f = around[(first + t) % 4];
            Place p = Place.before(player.getX(), player.getEyeLocation().getY(), player.getZ(), f.getModX(), f.getModZ());
            if (!isFree(player.getWorld(), p)) continue;
            place = p;
            turn = t;
            break;
        }
        if (place == null) {
            player.sendMessage("There is no room for the map here. It needs an open space in front of you, 4 blocks wide and 3 high.");
            return;
        }
        if (turn != 0) player.sendMessage("There is no room in front of you, so the map is "
            + (turn == 1 ? "to your right." : turn == 3 ? "to your left." : "behind you."));
        Wall wall = new Wall(player, place, new MapScreen(host.scan(), level, x, z));
        wall.screen.legend(!withoutLegend.contains(player.getUniqueId()));
        try {
            spawn(wall);
        } catch (IOException e) {
            remove(wall);
            player.sendMessage("The map could not be opened: " + e.getMessage());
            return;
        }
        walls.put(player.getUniqueId(), wall);
        AttributeInstance reach = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        if (reach != null && reach.getModifier(reachKey()) == null)   // the corners are just too far away otherwise
            reach.addTransientModifier(new AttributeModifier(reachKey(), 3, AttributeModifier.Operation.ADD_NUMBER));
        redraw(wall, true);
        readDetail(wall);
    }

    private NamespacedKey reachKey() { return new NamespacedKey(plugin, "map"); }

    private static boolean isFree(World world, Place p) {
        for (int c = 0; c < MapScreen.COLUMNS; c++)
            for (int r = 0; r < MapScreen.ROWS; r++)
                for (int closer = 0; closer < 2; closer++) {
                    int[] b = p.block(c, r, closer);
                    if (b[1] < world.getMinHeight() || b[1] >= world.getMaxHeight() || !world.getBlockAt(b[0], b[1], b[2]).isPassable()) return false;
                }
        return true;
    }

    private void spawn(Wall wall) throws IOException {
        List<MapView> maps = views();
        BlockFace front = wall.place.forwardX > 0 ? BlockFace.WEST : wall.place.forwardX < 0 ? BlockFace.EAST
            : wall.place.forwardZ > 0 ? BlockFace.NORTH : BlockFace.SOUTH;
        World world = wall.player.getWorld();
        for (int i = 0; i < TILES; i++) {
            int[] b = wall.place.block(i % MapScreen.COLUMNS, i / MapScreen.COLUMNS, 0);
            ItemStack item = new ItemStack(Material.FILLED_MAP);
            MapView view = maps.get(i);
            item.editMeta(MapMeta.class, m -> m.setMapView(view));
            GlowItemFrame frame = world.spawn(new Location(world, b[0] + 0.5, b[1] + 0.5, b[2] + 0.5), GlowItemFrame.class, f -> {
                f.setVisibleByDefault(false);
                f.setPersistent(false);
                f.setSilent(true);
                f.setFixed(true);
                f.setVisible(false);
                f.setFacingDirection(front, true);
                f.setItem(item, false);
                f.setItemDropChance(0);
            });
            wall.frames.add(frame);
            if (!frame.isValid()) throw new IOException("another plugin does not allow it here");
            wall.player.showEntity(plugin, frame);
        }
    }

    /** The maps are the same for everyone and kept for the next time, because a world never forgets a map. */
    private List<MapView> views() throws IOException {
        if (views != null) return views;
        Path file = plugin.getDataPath().resolve("maps.txt");
        List<Integer> ids = new ArrayList<>();
        try {
            if (Files.exists(file)) for (String s : Files.readString(file).strip().split(" ")) ids.add(Integer.parseInt(s));
        } catch (NumberFormatException e) {
            ids.clear();
        }
        List<MapView> out = new ArrayList<>();
        for (int i = 0; i < TILES; i++) {
            MapView view = i < ids.size() ? plugin.getServer().getMap(ids.get(i)) : null;
            // After an undo or in a new world, the same number can belong to a map that a player made.
            if (view == null || view.getCenterX() != OWN_CENTER || view.getCenterZ() != OWN_CENTER) {
                view = plugin.getServer().createMap(plugin.getServer().getWorlds().getFirst());
                view.setCenterX(OWN_CENTER);
                view.setCenterZ(OWN_CENTER);
            }
            List.copyOf(view.getRenderers()).forEach(view::removeRenderer);
            view.setTrackingPosition(false);
            int tile = i;
            view.addRenderer(new MapRenderer(true) {
                @Override public void render(MapView map, MapCanvas canvas, Player player) {
                    Wall wall = walls.get(player.getUniqueId());
                    if (wall == null) return;
                    byte[] pixels = wall.tiles[tile];
                    for (int p = 0; p < pixels.length; p++) canvas.setPixel(p & 127, p >> 7, pixels[p]);
                }
            });
            out.add(view);
        }
        Files.createDirectories(file.getParent());
        Files.writeString(file, out.stream().map(v -> String.valueOf(v.getId())).collect(Collectors.joining(" ")));
        return views = out;
    }

    boolean close(Player player) {
        Wall wall = walls.remove(player.getUniqueId());
        if (wall == null) return false;
        remove(wall);
        player.sendActionBar(Component.empty());
        save();
        return true;
    }

    private void remove(Wall wall) {
        wall.frames.forEach(Entity::remove);
        AttributeInstance reach = wall.player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        if (reach != null) reach.removeModifier(reachKey());
    }

    void closeAll() { List.copyOf(walls.values()).forEach(w -> close(w.player)); }

    /** Call after a new preview, or once the last one cannot be confirmed any more. */
    void refresh() {
        for (Wall wall : List.copyOf(walls.values())) {
            if (host.scan() == null) { close(wall.player); continue; }
            wall.screen.show(host.scan(), wall.screen.level());
            redraw(wall, true);
            readDetail(wall);
        }
    }

    private void redraw(Wall wall, boolean everything) {
        MapScreen screen = wall.screen;
        if (everything) {
            Painting p = host.painting();
            screen.painted(p.marks(), host.canConfirm(), p.canUndo(), p.canRedo());
            screen.player(wall.player.getLocation().getBlockX(), wall.player.getLocation().getBlockZ());
            wall.picture = screen.draw();
        }
        int[] now = wall.aim == null ? wall.picture : screen.withBrush(wall.picture, wall.aim[0], wall.aim[1]);
        for (int t = 0; t < TILES; t++) {
            byte[] tile = new byte[128 * 128];
            int corner = t / MapScreen.COLUMNS * 128 * MapScreen.WIDTH + t % MapScreen.COLUMNS * 128;
            for (int i = 0; i < tile.length; i++) tile[i] = color(now[corner + (i >> 7) * MapScreen.WIDTH + (i & 127)]);
            if (Arrays.equals(tile, wall.tiles[t])) continue;
            wall.tiles[t] = tile;
            wall.player.sendMap(views.get(t));
        }
    }

    @SuppressWarnings("removal")   // there is no other way to look up a map color
    private byte color(int rgb) { return palette.computeIfAbsent(rgb, c -> MapPalette.matchColor(new Color(c))); }

    /** Reads the part in view from disk if the preview did not keep that much detail. */
    private void readDetail(Wall wall) {
        int wanted = wall.screen.blocksPerPixel(), turn = ++wall.reading;
        wall.screen.detail(null);
        MapScreen.Scan scan = host.scan();
        if (scan == null || wanted >= scan.terrain().blocksPerPixel()) return;
        int[] area = wall.screen.area();
        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> {
            if (turn != wall.reading) return;   // moved on already
            try {
                Terrain finer = host.read(area, wanted);
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (turn != wall.reading || walls.get(wall.player.getUniqueId()) != wall) return;
                    wall.screen.detail(finer);
                    redraw(wall, true);
                });
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().warning("Could not read the terrain for the map: " + e);
            }
        });
    }

    private void tick() {
        tick++;
        if (unsaved && tick % 40 == 0) save();
        for (Wall wall : List.copyOf(walls.values())) {
            Player p = wall.player;
            if (!p.isOnline() || p.isDead() || !p.getWorld().equals(wall.from.getWorld())
                || p.getLocation().distance(wall.from) > FURTHEST) { close(p); continue; }
            if (tick % 2 != 0) continue;
            wall.aim = aim(wall);
            long at = wall.aim == null || !wall.screen.onLand(wall.aim[0], wall.aim[1]) ? Long.MIN_VALUE
                : Chunks.key(wall.screen.blockX(wall.aim[0]) >> 4, wall.screen.blockZ(wall.aim[1]) >> 4);
            if (at != wall.drawnAt) {
                wall.drawnAt = at;
                if (wall.screen.tool() != Tool.MOVE) redraw(wall, false);
            }
            if (tick % 4 != 0 || wall.aim == null) continue;
            p.sendActionBar(Component.text(tick < wall.hintUntil ? wall.hint : wall.screen.describe(wall.aim[0], wall.aim[1])));
        }
    }

    private static int[] aim(Wall wall) {
        Location eye = wall.player.getEyeLocation();
        org.bukkit.util.Vector to = eye.getDirection();
        return wall.place.aim(eye.getX(), eye.getY(), eye.getZ(), to.getX(), to.getY(), to.getZ());
    }

    private Wall wallWith(Entity frame) {
        for (Wall w : walls.values()) if (w.frames.contains(frame)) return w;
        return null;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRightClick(PlayerInteractEntityEvent e) {
        Wall wall = wallWith(e.getRightClicked());
        if (wall == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND || wall.player != e.getPlayer()) return;
        boolean held = tick - wall.lastRight <= SAME_HOLD;
        wall.lastRight = tick;
        int[] at = wall.aim = aim(wall);
        if (at == null) return;
        boolean onLand = wall.screen.onLand(at[0], at[1]);
        if (!onLand) wall.screen.liftBrush();
        if (onLand && wall.screen.tool() != Tool.MOVE) paint(wall, at, held);
        else if (!held) click(wall, at);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onLeftClick(PrePlayerAttackEntityEvent e) {
        Wall wall = wallWith(e.getAttacked());
        if (wall == null) return;
        e.setCancelled(true);
        int[] at = wall.aim = aim(wall);
        if (at == null || wall.player != e.getPlayer()) return;
        // Many people try this to paint. Moving the map would only confuse them.
        if (wall.screen.canBrush() && wall.screen.onLand(at[0], at[1])) hint(wall, "Hold RIGHT click to paint. To move the map, press MOVE first");
        else click(wall, at);
    }

    @EventHandler(ignoreCancelled = true)
    public void onScroll(PlayerItemHeldEvent e) {
        Wall wall = walls.get(e.getPlayer().getUniqueId());
        int[] at = wall == null ? null : aim(wall);
        if (at == null) return;
        e.setCancelled(true);
        int steps = e.getNewSlot() - e.getPreviousSlot();
        boolean up = steps < 0 != Math.abs(steps) > 4;   // from the last slot to the first is one step down
        wall.aim = at;
        if (e.getPlayer().isSneaking() && wall.screen.tool() != Tool.MOVE) {
            wall.screen.resize(up ? 1 : -1);
            redraw(wall, true);
        } else {
            zoom(wall, up, at);
        }
    }

    @EventHandler public void onDamage(EntityDamageEvent e) { if (wallWith(e.getEntity()) != null) e.setCancelled(true); }

    @EventHandler public void onBreak(HangingBreakEvent e) { if (wallWith(e.getEntity()) != null) e.setCancelled(true); }

    @EventHandler public void onQuit(PlayerQuitEvent e) { close(e.getPlayer()); }

    private void zoom(Wall wall, boolean in, int[] at) {
        boolean onMap = wall.screen.onLand(at[0], at[1]);
        if (!wall.screen.zoom(in, onMap ? at[0] : MapScreen.MAP / 2, onMap ? at[1] : MapScreen.HEIGHT / 2)) return;
        redraw(wall, true);
        readDetail(wall);
    }

    private void click(Wall wall, int[] at) {
        MapScreen screen = wall.screen;
        Player player = wall.player;
        painter = null;   // what is painted from here on is a new stroke, also if the button stays down
        wall.releasedBrush = true;
        if (screen.onLand(at[0], at[1])) {
            screen.center(screen.blockX(at[0]), screen.blockZ(at[1]));
            redraw(wall, true);
            readDetail(wall);
            return;
        }
        MapScreen.Button button = screen.buttonAt(at[0], at[1]);
        if (button == null) return;
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1);
        Painting painting = host.painting();
        boolean paints = switch (button.action()) {
            case TOOL -> !button.value().equals(Tool.MOVE.name());
            case UNDO, REDO, CLEAR, CHOOSE -> true;
            default -> false;
        };
        if (paints && !host.canConfirm()) {
            hint(wall, "This preview is no longer valid. Run /chunkrefresh preview again to paint or choose");
            return;
        }
        switch (button.action()) {
            case LEVEL -> screen.level(Level.valueOf(button.value()));
            case ZOOM_IN, ZOOM_OUT -> { zoom(wall, button.action() == Action.ZOOM_IN, at); return; }
            case ME -> {
                screen.center(player.getLocation().getBlockX(), player.getLocation().getBlockZ());
                readDetail(wall);
            }
            case TOOL -> screen.tool(Tool.valueOf(button.value()));
            case SMALLER -> screen.resize(-1);
            case LARGER -> screen.resize(1);
            case UNDO -> { if (painting.undo()) painted(); }
            case REDO -> { if (painting.redo()) painted(); }
            case CLEAR -> { if (painting.paint(painting.marks().keySet(), null, true)) painted(); }
            case LEGEND -> {
                screen.legend(!screen.legend());
                if (screen.legend()) withoutLegend.remove(player.getUniqueId());
                else withoutLegend.add(player.getUniqueId());
            }
            case CHOOSE -> { host.choose(player, screen.level()); return; }
            case CLOSE -> { close(player); return; }
        }
        redraw(wall, true);
    }

    private void paint(Wall wall, int[] at, boolean held) {
        if (!host.canConfirm()) { hint(wall, "This preview is no longer valid. Run /chunkrefresh preview again to paint"); return; }
        MapScreen screen = wall.screen;
        boolean goOn = held && !wall.releasedBrush;
        wall.releasedBrush = false;
        Set<Long> chunks = screen.brushTo(at[0], at[1], goOn);
        chunks.removeIf(k -> !screen.saved(k));
        if (!goOn && painter == wall) painter = null;
        switch (screen.tool()) {
            case KEEP -> mark(wall, chunks, Painting.Mark.KEEP);
            case RENEW -> renew(wall, chunks);
            default -> mark(wall, chunks, null);
        }
    }

    /** What is guarded gets a mark of its own, so that a build that is not there yet stays safe. */
    private void renew(Wall wall, Set<Long> chunks) {
        Selection s = wall.screen.selection();
        Map<Boolean, List<Long>> byGuarded = chunks.stream().collect(Collectors.partitioningBy(k -> s.guarded(Chunks.x(k), Chunks.z(k))));
        mark(wall, byGuarded.get(false), Painting.Mark.RENEW);
        mark(wall, byGuarded.get(true), Painting.Mark.RENEW_ALL);
        if (!byGuarded.get(true).isEmpty()) hint(wall, "Careful: this also renews builds, lit places or protected land. UNDO takes it back");
    }

    private void mark(Wall wall, Collection<Long> chunks, Painting.Mark mark) {
        if (!host.painting().paint(chunks, mark, painter != wall)) return;   // the first change still has to start a stroke of its own
        painter = wall;
        painted();
    }

    private void hint(Wall wall, String text) {
        wall.hint = text;
        wall.hintUntil = tick + 50;
        wall.player.sendActionBar(Component.text(text, NamedTextColor.YELLOW));
    }

    /** Everyone looks at the same paint. */
    private void painted() {
        unsaved = true;
        walls.values().forEach(w -> redraw(w, true));
    }

    private void save() {
        if (!unsaved) return;
        unsaved = false;
        try {
            host.painting().save(Painting.file(plugin.getDataPath()));
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save what was painted on the map: " + e);
        }
    }
}
