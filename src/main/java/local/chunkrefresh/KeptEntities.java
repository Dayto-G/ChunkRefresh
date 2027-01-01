package local.chunkrefresh;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Finds chunks holding entities that players own, named or put there. */
final class KeptEntities {
    /** Also part of some generated structures, so these only count outside them. */
    private static final Pattern DECORATION = Pattern.compile("minecraft:(item_frame|glow_item_frame|painting|armor_stand|mannequin"
        + "|(item|block|text)_display|(chest|hopper|furnace)_minecart|(.*_)?chest_(boat|raft))");

    /** Animals that never generate with a saddle. */
    private static final Set<Object> RIDEABLE = Set.of("minecraft:horse", "minecraft:donkey", "minecraft:mule", "minecraft:camel",
        "minecraft:camel_husk", "minecraft:pig", "minecraft:strider", "minecraft:skeleton_horse", "minecraft:zombie_horse");

    private KeptEntities() {}

    interface Visitor { void visit(int cx, int cz, boolean decorationsOnly); }

    static void scan(Path file, int rx, int rz, double[][] centers, double radius, Structures structures, Visitor keep) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            Chunks.eachChunk(f, rx, rz, (location, cx, cz) -> {
                if (Chunks.inside(cx, cz, centers, radius)) return;
                try {
                    Object entities = Chunks.readChunk(f, location, file.getParent(), cx, cz, Set.of("Entities")).get("Entities");
                    if (any(entities, KeptEntities::belongsToPlayer)) keep.visit(cx, cz, false);
                    else if (any(entities, e -> isDecoration(e, cx, cz, structures))) keep.visit(cx, cz, true);
                } catch (IOException | RuntimeException e) {
                    keep.visit(cx, cz, false);   // cannot tell, so keep it
                }
            });
        }
    }

    private static boolean any(Object entities, Predicate<Map<?, ?>> wanted) {
        if (entities instanceof List<?> list)
            for (Object o : list) if (o instanceof Map<?, ?> e && (wanted.test(e) || any(e.get("Passengers"), wanted))) return true;
        return false;
    }

    private static boolean isDecoration(Map<?, ?> e, int cx, int cz, Structures structures) {
        return e.get("id") instanceof String id && DECORATION.matcher(id).matches() && e.get("Pos") instanceof List<?> p && p.size() == 3
            && !structures.canHaveMade(id, cx, cz, floor(p.get(0)), floor(p.get(1)), floor(p.get(2)));
    }

    static boolean belongsToPlayer(Map<?, ?> e) {
        return e.containsKey("CustomName")
            // Arrows and dropped items have an owner too. Village camels and trap horses are tame without an owner.
            || e.containsKey("Owner") && (e.containsKey("Sitting") || e.containsKey("Tame"))
            || e.get("Trusted") instanceof List<?> friends && !friends.isEmpty()   // a fox
            || e.get("equipment") instanceof Map<?, ?> worn && (worn.containsKey("saddle") && RIDEABLE.contains(e.get("id"))
                || worn.containsKey("body") && "minecraft:happy_ghast".equals(e.get("id")))   // its harness
            // How older versions saved a saddle. Pigs and striders without one have a 0.
            || e.containsKey("SaddleItem") || e.get("Saddle") instanceof Number on && on.intValue() != 0
            || isLeashed(e);
    }

    /** Older versions wrote it with a capital. A wandering trader holds its own llamas, so those only count on a fence, which has a position. */
    private static boolean isLeashed(Map<?, ?> e) {
        Object leash = e.containsKey("leash") ? e.get("leash") : e.get("Leash");
        boolean onFence = leash instanceof int[] || leash instanceof Map<?, ?> old && old.containsKey("X");
        return leash != null && (onFence || !"minecraft:trader_llama".equals(e.get("id")));
    }

    private static int floor(Object n) { return (int) Math.floor(((Number) n).doubleValue()); }
}
