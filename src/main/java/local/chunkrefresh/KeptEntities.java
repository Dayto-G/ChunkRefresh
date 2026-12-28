package local.chunkrefresh;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Finds chunks holding entities that players own, named or put there. */
final class KeptEntities {
    /** Also part of some generated structures, so these only count outside them. */
    private static final Pattern DECORATION = Pattern.compile("minecraft:(item_frame|glow_item_frame|painting|armor_stand|mannequin"
        + "|(item|block|text)_display|(chest|hopper|furnace)_minecart|.*_chest_(boat|raft))");

    /** Animals that never generate with a saddle. */
    private static final Set<Object> RIDEABLE = Set.of("minecraft:horse", "minecraft:donkey", "minecraft:mule", "minecraft:camel",
        "minecraft:pig", "minecraft:strider");

    private KeptEntities() {}

    /** @param structures null to look only for animals and named mobs, not decorations */
    static List<Long> scan(Path file, int rx, int rz, double[][] centers, double radius, PlacedBlocks structures) throws IOException {
        List<Long> keep = new ArrayList<>();
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            byte[] head = new byte[4096];
            f.readFully(head);
            for (int i = 0; i < 1024; i++) {
                int location = ByteBuffer.wrap(head).getInt(i * 4), cx = rx * 32 + (i & 31), cz = rz * 32 + (i >> 5);
                if (location == 0 || Chunks.inside(cx, cz, centers, radius)) continue;
                boolean found;
                try {
                    found = any(Chunks.readChunk(f, location, file.getParent(), cx, cz, Set.of("Entities")).get("Entities"), cx, cz, structures);
                } catch (IOException | RuntimeException e) {
                    found = true;   // cannot tell, so keep it
                }
                if (found) keep.add(Chunks.key(cx, cz));
            }
        }
        return keep;
    }

    private static boolean any(Object entities, int cx, int cz, PlacedBlocks structures) {
        if (!(entities instanceof List<?> list)) return false;
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> e)) continue;
            if (belongsToPlayer(e) || any(e.get("Passengers"), cx, cz, structures)) return true;
            if (structures != null && e.get("id") instanceof String id && DECORATION.matcher(id).matches() && e.get("Pos") instanceof List<?> p && p.size() == 3
                && !structures.insideStructure(cx, cz, floor(p.get(0)), floor(p.get(1)), floor(p.get(2)))) return true;
        }
        return false;
    }

    static boolean belongsToPlayer(Map<?, ?> e) {
        return e.containsKey("CustomName")
            // Arrows and dropped items have an owner too. Village camels and trap horses are tame without an owner.
            || e.containsKey("Owner") && (e.containsKey("Sitting") || e.containsKey("Tame"))
            || e.get("equipment") instanceof Map<?, ?> worn && worn.containsKey("saddle") && RIDEABLE.contains(e.get("id"))
            // A wandering trader brings its llamas on a leash.
            || e.containsKey("leash") && !"minecraft:trader_llama".equals(e.get("id"));
    }

    private static int floor(Object n) { return (int) Math.floor(((Number) n).doubleValue()); }
}
