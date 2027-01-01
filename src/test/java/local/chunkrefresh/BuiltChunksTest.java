package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class BuiltChunksTest {
    @TempDir Path folder;

    /** A section at Y 4 (blocks 64 to 79) that is air except for one block at x 3, y 65, z 2 of the chunk. */
    private PlacedBlocks.Found with(Object block, boolean visited, int sectionY) {
        long[] data = new long[256];
        int index = 256 + 2 * 16 + 3;
        data[index / 16] = 1L << index % 16 * 4;
        Map<String, Object> chunk = Map.of("sections", List.of(Map.of("Y", (byte) sectionY,
            "block_states", Map.of("palette", List.of("minecraft:air", block), "data", data))));
        return new PlacedBlocks(new Structures(folder)).look(chunk, 0, 0, visited, Rules.Builds.ALL).found();
    }

    @Test void findsPlacedBlocksInEveryPaletteFormat() {
        assertEquals(PlacedBlocks.Found.PLACED, with("minecraft:torch", true, 4));
        assertEquals(PlacedBlocks.Found.PLACED, with(Map.of("", "minecraft:torch"), true, 4));
        assertEquals(PlacedBlocks.Found.PLACED, with(Map.of("id", "minecraft:oak_stairs", "properties", Map.of()), true, 4));
        assertEquals(PlacedBlocks.Found.PLACED, with(Map.of("Name", "minecraft:powered_rail"), true, 4));
        assertEquals(PlacedBlocks.Found.NOTHING, with("minecraft:stone", true, 4));
    }

    @Test void blocksNeedAVisitButPortalsDoNot() {
        assertEquals(PlacedBlocks.Found.NOTHING, with("minecraft:torch", false, 4));
        assertEquals(PlacedBlocks.Found.PORTAL, with("minecraft:nether_portal", false, 4));
    }

    @Test void cobblestoneFromLavaUndergroundDoesNotCount() {
        assertEquals(PlacedBlocks.Found.PLACED, with("minecraft:cobblestone", true, 4));
        assertEquals(PlacedBlocks.Found.NOTHING, with("minecraft:cobblestone", true, 0));
    }

    @Test void onlyChestsWithoutLootOrDungeonFloorCount() {
        assertEquals(PlacedBlocks.Found.PLACED, chest("minecraft:stone", 4, Map.of("id", "minecraft:chest", "x", 3, "y", 65, "z", 2)));
        assertEquals(PlacedBlocks.Found.NOTHING, chest("minecraft:stone", 4, Map.of("id", "minecraft:chest", "x", 3, "y", 65, "z", 2, "LootTable", "a")));
        assertEquals(PlacedBlocks.Found.PLACED, chest("minecraft:stone", 4, Map.of("id", "minecraft:chest", "x", 4, "y", 65, "z", 2, "LootTable", "a")));
        assertEquals(PlacedBlocks.Found.NOTHING, chest("minecraft:mossy_cobblestone", 4, Map.of("id", "minecraft:chest", "x", 3, "y", 65, "z", 2)));
    }

    @Test void aCobblestoneFloorIsOnlyADungeonUnderground() {
        Map<String, Object> chest = Map.of("id", "minecraft:chest");
        assertEquals(PlacedBlocks.Found.PLACED, chest("minecraft:cobblestone", 4, chest));
        assertEquals(PlacedBlocks.Found.NOTHING, chest("minecraft:cobblestone", 1, chest));
    }

    @Test void mossFarBelowDoesNotMakeADungeon() {
        long[] house = new long[256], cave = new long[256];
        house[16 + 2] = 1L << 3 * 4;    // the chest, with the floor under it
        house[2] = 2L << 3 * 4;
        cave[2] = 3L << 3 * 4;
        List<String> palette = List.of("minecraft:air", "minecraft:chest", "minecraft:cobblestone", "minecraft:mossy_cobblestone");
        for (int depth : new int[] {4, 0}) {
            Map<String, Object> chunk = Map.of("sections", List.of(Map.of("Y", (byte) 4, "block_states", Map.of("palette", palette, "data", house)),
                Map.of("Y", (byte) (depth - 1), "block_states", Map.of("palette", palette, "data", cave))));
            assertEquals(PlacedBlocks.Found.PLACED, new PlacedBlocks(new Structures(folder)).look(chunk, 0, 0, true, Rules.Builds.CLEAR).found());
        }
        assertTrue(PlacedBlocks.isTypical("minecraft:shulker_box"));
    }

    /** A chest at x 3, z 2 and the second height of a section, with the given block under it. */
    private PlacedBlocks.Found chest(String floor, int sectionY, Map<String, Object> blockEntity) {
        long[] data = new long[256];
        int index = 256 + 2 * 16 + 3;
        data[index / 16] = 1L << index % 16 * 4;
        data[index / 16 - 16] = 2L << index % 16 * 4;
        Map<String, Object> chunk = Map.of("block_entities", List.of(blockEntity), "sections", List.of(Map.of("Y", (byte) sectionY,
            "block_states", Map.of("palette", List.of("minecraft:air", "minecraft:chest", floor), "data", data))));
        return new PlacedBlocks(new Structures(folder)).look(chunk, 0, 0, true, Rules.Builds.CLEAR).found();
    }

    /** Blocks at y 65 in a row from x 0, below or at the top of a column that is as high as given. */
    private PlacedBlocks.Found clear(String block, int blocks, int highest) {
        long[] data = new long[256], heights = new long[37];
        for (int x = 0; x < blocks; x++) data[16] |= 1L << x * 4;
        for (int i = 0; i < 256; i++) heights[i / 7] |= (long) (highest + 1 + 64) << i % 7 * 9;
        return new PlacedBlocks(new Structures(folder)).look(Map.of("yPos", -4, "Heightmaps", Map.of("MOTION_BLOCKING_NO_LEAVES", heights),
            "sections", List.of(Map.of("Y", (byte) 4, "block_states", Map.of("palette", List.of("minecraft:air", block), "data", data)))),
            0, 0, true, Rules.Builds.CLEAR).found();
    }

    @Test void torchesInCavesAreNotClearBuilds() {
        assertEquals(PlacedBlocks.Found.NOTHING, clear("minecraft:wall_torch", 9, 66));
        assertEquals(PlacedBlocks.Found.FEW, clear("minecraft:torch", 1, 64));
        assertEquals(PlacedBlocks.Found.PLACED, clear("minecraft:torch", 4, 64));
        assertEquals(PlacedBlocks.Found.FEW, clear("minecraft:cobblestone", 3, 65));
        assertEquals(PlacedBlocks.Found.PLACED, clear("minecraft:rail", 1, 200));
        assertEquals(PlacedBlocks.Found.PLACED, clear("minecraft:red_bed", 1, 200));
    }

    /** A tunnel through stone from y 60 down to the east, with a torch on the fourth step. */
    private LitCaves.Stairs stairs(int steps, int width, int height, int tread) {
        int[] cover = new int[256];
        java.util.Arrays.fill(cover, 70);
        LitCaves.Blocks b = new LitCaves.Blocks(cover);
        byte[][] sections = new byte[5][4096];
        for (int i = 0; i < steps; i++)
            for (int w = 0; w < width; w++)
                for (int h = 0; h < height; h++) {
                    int y = 60 - i / tread + h;
                    sections[y >> 4][(y & 15) << 8 | (5 + w) << 4 | i] = LitCaves.OPEN;
                }
        for (int s = 0; s < 5; s++) b.add(s, sections[s]);
        return b.stairs(List.of(new int[] {3, 60 - 3 / tread + 1, 5}));
    }

    @Test void recognisesDugStairways() {
        assertEquals(LitCaves.Stairs.WHOLE, stairs(8, 1, 3, 1));
        assertEquals(LitCaves.Stairs.WHOLE, stairs(16, 2, 4, 1));
        assertEquals(LitCaves.Stairs.WHOLE, stairs(16, 3, 3, 1));
        assertEquals(LitCaves.Stairs.WHOLE, stairs(16, 1, 3, 2));
        assertEquals(LitCaves.Stairs.PART, stairs(4, 1, 3, 1));
        assertEquals(LitCaves.Stairs.NONE, stairs(16, 1, 2, 100), "a flat tunnel");
        assertEquals(LitCaves.Stairs.NONE, stairs(16, 6, 3, 1), "a slope in a cave");
        assertEquals(LitCaves.Stairs.NONE, stairs(16, 1, 9, 1), "a ravine");
    }

    /** Chunks from x and z 0 with this many torches each, without the ones left out. */
    private static Map<Long, Integer> torches(int width, int depth, int each, Long... leftOut) {
        Map<Long, Integer> out = new java.util.HashMap<>();
        for (int x = 0; x < width; x++) for (int z = 0; z < depth; z++) out.put(Chunks.key(x, z), each);
        out.keySet().removeAll(List.of(leftOut));
        return out;
    }

    @Test void keepsLitCavesAsAWhole() {
        Map<Long, Integer> cave = torches(5, 5, 6, Chunks.key(2, 2), Chunks.key(2, 3));
        cave.put(Chunks.key(6, 2), 1);
        cave.put(Chunks.key(20, 2), 5);
        java.util.Set<Long> found = LitCaves.find(cave);
        assertTrue(found.containsAll(torches(5, 5, 1).keySet()), "also the part without torches");
        assertTrue(found.contains(Chunks.key(6, 2)) && !found.contains(Chunks.key(20, 2)) && !found.contains(Chunks.key(2, 7)));
    }

    @Test void miningTripsAreNotLitCaves() {
        assertEquals(java.util.Set.of(), LitCaves.find(torches(100, 1, 6)), "a long trail");
        assertEquals(java.util.Set.of(), LitCaves.find(torches(3, 3, 10)), "a small cave");
    }

    /** Saves chunk 0, 0 with a structure that starts there: two pieces, from x 0 to 31 and y 10 to 20. */
    private void saveStart(String id) throws IOException {
        var b = new java.io.ByteArrayOutputStream();
        var o = new java.io.DataOutputStream(b);
        o.writeByte(10); o.writeUTF("");
        for (String s : List.of("structures", "starts", id)) { o.writeByte(10); o.writeUTF(s); }
        o.writeByte(9); o.writeUTF("Children"); o.writeByte(10); o.writeInt(2);
        for (int x = 0; x < 32; x += 16) {
            o.writeByte(11); o.writeUTF("BB"); o.writeInt(6);
            for (int n : new int[] {x, 10, 0, x + 15, 20, 15}) o.writeInt(n);
            o.writeByte(0);
        }
        for (int i = 0; i < 4; i++) o.writeByte(0);
        try (var f = new java.io.RandomAccessFile(folder.resolve("r.0.0.mca").toFile(), "rw")) {
            f.writeInt(2 << 8 | 1);
            f.seek(8192);
            f.writeInt(b.size() + 1);
            f.writeByte(3);
            f.write(b.toByteArray());
            f.setLength(12288);
        }
    }

    /** A chunk under the ground with some blocks in a row at y 17, that refers to a structure starting in chunk 0, 0. */
    private static Map<String, Object> inStructure(String id, String block, int count) {
        long[] data = new long[256], heights = new long[37];
        for (int i = 0; i < count; i++) data[16] |= 1L << i * 4;
        for (int i = 0; i < 256; i++) heights[i / 7] |= 135L << i % 7 * 9;
        return Map.of("Heightmaps", Map.of("MOTION_BLOCKING_NO_LEAVES", heights), "yPos", -4,
            "structures", Map.of("References", Map.of(id, new long[] {0})),
            "sections", List.of(Map.of("Y", (byte) 1, "block_states", Map.of("palette", List.of("minecraft:air", block), "data", data))));
    }

    @Test void structuresWithManyTorchesAreExplored() throws IOException {
        String id = "minecraft:trial_chambers";
        saveStart(id);
        Structures structures = new Structures(folder);
        PlacedBlocks p = new PlacedBlocks(structures);
        PlacedBlocks.Look look = p.look(inStructure(id, "minecraft:torch", 9), 0, 0, true, Rules.Builds.CLEAR);
        assertEquals(Map.of(id + "@0", 9), look.inStructures());
        assertEquals(PlacedBlocks.Found.NOTHING, look.found());
        assertEquals(java.util.Set.of(), structures.explored(id + "@0", 7));
        assertEquals(java.util.Set.of(Chunks.key(0, 0), Chunks.key(1, 0)), structures.explored(id + "@0", 9));
    }

    @Test void restsOfStructuresWithoutTheirStartStaySecret() {
        for (String[] s : new String[][] {{"mineshaft", "oak_planks"}, {"stronghold", "stone_bricks"}, {"trial_chambers", "red_bed"}, {"ancient_city", "gray_wool"}}) {
            String id = "minecraft:" + s[0];
            Structures structures = new Structures(folder);
            PlacedBlocks p = new PlacedBlocks(structures);
            assertEquals(PlacedBlocks.Found.NOTHING, p.look(inStructure(id, "minecraft:" + s[1], 9), 0, 0, true, Rules.Builds.CLEAR).found(), id);
            assertEquals(PlacedBlocks.Found.PLACED, p.look(inStructure(id, "minecraft:enchanting_table", 1), 0, 0, true, Rules.Builds.CLEAR).found(), id);
            assertEquals(java.util.Set.of(), structures.explored(id + "@0", 999));
        }
    }

    @Test void cavesAreRecognisedWithoutSavedHeights() {
        assertEquals(PlacedBlocks.Found.NOTHING, torchesUnder("minecraft:stone"));
        assertEquals(PlacedBlocks.Found.PLACED, torchesUnder("minecraft:oak_leaves"));
        assertEquals(PlacedBlocks.Found.PLACED, torchesUnder("minecraft:air"));
    }

    /** Four torches at y 65 with a layer of the given block at y 70, in a chunk without height map. */
    private PlacedBlocks.Found torchesUnder(String roof) {
        long[] data = new long[256];
        data[16] = 0x1111;
        for (int i = 6 * 16; i < 7 * 16; i++) data[i] = 0x2222222222222222L;
        return new PlacedBlocks(new Structures(folder)).look(Map.of("yPos", -4, "Heightmaps", Map.of(), "sections", List.of(Map.of("Y", (byte) 4,
            "block_states", Map.of("palette", List.of("minecraft:air", "minecraft:torch", roof), "data", data)))), 0, 0, true, Rules.Builds.CLEAR).found();
    }

    @Test void changedNumbersFromOldConfigsStayInUse() {
        Rules changed = new Rules(30, 1, Rules.Builds.CLEAR, 1, Rules.Entities.ALL);
        assertEquals(Level.BALANCED.rules, new Rules(5, 3, Rules.Builds.CLEAR, 1, Rules.Entities.ALL).fromOldConfig());
        assertEquals(changed, changed.fromOldConfig());
        for (Level level : Level.STANDARD) {
            assertTrue(level.describe().startsWith(level + ":"));
            assertFalse(level.rules.isCustom());
        }
        assertTrue(changed.isCustom());
    }

    @Test void naturalLookalikesDoNotCount() {
        for (String n : new String[] {"moss_carpet", "pale_moss_carpet", "sandstone_slab", "terracotta", "oak_log", "packed_ice"})
            assertFalse(PlacedBlocks.isTypical("minecraft:" + n), n);
    }

    @Test void recognisesWhatPlayersOwn() {
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:wolf", "Owner", 1, "Sitting", 0)));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:horse", "Owner", 1, "Tame", 1)));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:cow", "CustomName", "Bessie")));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:camel", "Tame", 1, "equipment", Map.of("saddle", Map.of()))));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:happy_ghast", "equipment", Map.of("body", Map.of()))));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:camel_husk", "equipment", Map.of("saddle", Map.of()))));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:fox", "Trusted", List.of(new int[4]))));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:trader_llama", "leash", new int[3])));
        assertFalse(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:trader_llama", "leash", Map.of("UUID", new int[4]))));
        assertFalse(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:fox", "Trusted", List.of())));
        assertFalse(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:camel", "Tame", 1)));
        assertFalse(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:arrow", "Owner", 1)));
        assertFalse(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:trader_llama", "leash", 1)));
    }

    @Test void recognisesWhatOlderVersionsSaved() {
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:pig", "Saddle", (byte) 1)));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:horse", "SaddleItem", Map.of())));
        assertTrue(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:cow", "Leash", Map.of())));
        assertFalse(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:pig", "Saddle", (byte) 0)));
        assertFalse(KeptEntities.belongsToPlayer(Map.of("id", "minecraft:trader_llama", "Leash", Map.of())));
    }

    @Test void keepListSurvivesSavingAndRefusesDamage() throws IOException {
        File file = folder.resolve("keep.yml").toFile();
        assertEquals(List.of(), KeepList.load(file));
        List<KeepList.Area> areas = new ArrayList<>(List.of(new KeepList.Area(100, -200, 64), new KeepList.Area(0, 0, 0)));
        KeepList.save(file, areas);
        assertEquals(areas, KeepList.load(file));
        for (String damaged : List.of("areas: ['100,-200']", "areas: 100,-200,64", "area: ['100,-200,64']", "areas: [[100, -200, 64]]", "")) {
            Files.writeString(file.toPath(), damaged);
            assertThrows(IOException.class, () -> KeepList.load(file), damaged);
        }
        KeepList.save(file, List.of());
        assertEquals(List.of(), KeepList.load(file));
    }

    @Test void aWrongNumberForUnkeepShowsUnkeep() {
        List<Object> answers = new ArrayList<>();
        CommandSender person = (CommandSender) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {CommandSender.class},
            (p, method, values) -> { answers.add(values[0]); return null; });
        CommandSourceStack source = (CommandSourceStack) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {CommandSourceStack.class},
            (p, method, values) -> person);
        new Commands(null, null, null, null, null, null).execute(source, new String[] {"unkeep", "#2"});
        assertEquals(List.of("Use whole numbers, such as: /chunkrefresh unkeep 2"), answers);
    }

    @Test void plansKeepOwnRadiiAndOldPlansStillLoad() throws IOException {
        Path file = folder.resolve("pending.properties");
        Rules rules = new Rules(120, 1, Rules.Builds.CLEAR, 1, Rules.Entities.PETS);
        new Plan(folder, new double[][] {{1, 2}, {3, 4, 50}}, 1000, rules, Map.of(), folder, "a.jar", "b.jar", "s", "l", "").save(file);
        Plan p = Plan.load(file);
        assertArrayEquals(new double[] {3, 4, 50}, p.centers()[1]);
        assertEquals(rules, p.rules());
        assertTrue(Chunks.inside(3, 0, p.centers(), 0));
        assertFalse(Chunks.inside(10, 0, p.centers(), 0));
        Files.write(file, Files.readAllLines(file).stream().filter(l -> !l.startsWith("keep-placed") && !l.startsWith("placed-") && !l.startsWith("keep-ent")).toList());
        assertEquals(new Rules(120, 1, Rules.Builds.NONE, 0, Rules.Entities.NONE), Plan.load(file).rules());
        Files.writeString(file, Files.readString(file) + "keep-placed=true\nplaced-buffer=1\nkeep-entities=true\n");
        assertEquals(new Rules(120, 1, Rules.Builds.ALL, 1, Rules.Entities.ALL), Plan.load(file).rules());
    }
}
