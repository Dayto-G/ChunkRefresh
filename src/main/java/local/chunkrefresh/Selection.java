package local.chunkrefresh;

import java.util.Map;
import java.util.Set;
import local.chunkrefresh.PreviewMap.Kind;

/**
 * Decides for each chunk whether it stays, and why. The preview, the map in the game and the update itself all ask this.
 *
 * @param centers {x, z}, or {x, z, own radius} for areas on the keep list
 * @param marks   what people painted by hand
 */
record Selection(double[][] centers, double radius, Found found, Map<Long, Painting.Mark> marks) {
    /**
     * What a scan found.
     *
     * @param kept    chunks that stay outside the radius, with the reason
     * @param owned   those with something of a player in the chunk itself, or that cannot be read. Not the chunks around them
     * @param players chunks where someone logged out or respawns
     */
    record Found(Map<Long, Kind> kept, Set<Long> owned, Set<Long> players) {}

    Selection with(Map<Long, Painting.Mark> other) { return new Selection(centers, radius, found, other); }

    Kind kind(int cx, int cz) {
        Painting.Mark mark = marks.get(Chunks.key(cx, cz));
        if (mark == null) return byLevel(cx, cz);
        if (mark == Painting.Mark.KEEP) return Kind.PAINTED;
        if (found.players.contains(Chunks.key(cx, cz))) return Kind.PLAYER;
        Kind level = byLevel(cx, cz);
        return level == Kind.REMOVED || mark == Painting.Mark.RENEW && guarded(cx, cz) ? level : Kind.ERASED;
    }

    /** Without what was painted. */
    Kind byLevel(int cx, int cz) {
        boolean listed = false;
        for (double[] c : centers) {
            if (!Chunks.inside(cx, cz, c, c.length > 2 ? c[2] : radius)) continue;
            if (c.length == 2) return Kind.NEAR;
            listed = true;
        }
        return found.kept.getOrDefault(Chunks.key(cx, cz), listed ? Kind.LISTED : Kind.REMOVED);
    }

    /** Whether only RENEW_ALL can remove this chunk. */
    boolean guarded(int cx, int cz) {
        return Chunks.inside(cx, cz, centers, radius) || found.owned.contains(Chunks.key(cx, cz));
    }
}
