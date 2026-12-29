package local.chunkrefresh;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tells what players made underground with nothing but torches: big caves that they lit up, and stairways that they dug.
 * The numbers come from trying out both on caves of real worlds, next to mining trips that only leave a trail of torches.
 */
final class LitCaves {
    /** This many torches in a chunk and the 8 around it light up the cave. A trail stays below it. */
    private static final int CLOSE = 30;
    /** This many torches close together make it a big cave. */
    private static final int MANY = 100;
    /** Chunks between two torches that can still belong together. */
    private static final int STEP = 2;
    /** Caves are rarely this regular. A wide stairway looks more like a cave, so it has to be longer. */
    private static final int STEPS = 6, STEPS_IF_WIDE = 8, STEPS_IF_GENTLE = 10, WIDE = 3, HIGHEST = 5;
    /** At the edge of a chunk, only a part of a stairway may be in it. Several of those, as in a spiral, also make a stairway. */
    private static final int STEPS_OF_PART = 3, PARTS = 3;
    /** How far from a step to look for its torch, along the wall and up. */
    private static final int REACH = 3;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    static final byte SOLID = 0, OPEN = 1, FLUID = 2;

    enum Stairs { NONE, PART, WHOLE }

    private LitCaves() {}

    /** Adds the parts that go on from a stairway to it. */
    static void addParts(Set<Long> stairs, Set<Long> parts) {
        Deque<Long> todo = new ArrayDeque<>(stairs);
        while (!todo.isEmpty()) for (long n : around(todo.poll(), STEP)) if (parts.contains(n) && stairs.add(n)) todo.add(n);
    }

    /**
     * The chunks of all big lit caves as a whole, also the parts in between without a torch.
     *
     * @param torches how many torches each chunk has under the ground
     */
    static Set<Long> find(Map<Long, Integer> torches) {
        Set<Long> close = new HashSet<>();
        for (long k : torches.keySet()) {
            int sum = 0;
            for (long n : around(k, 1)) sum += torches.getOrDefault(n, 0);
            if (sum >= CLOSE) close.add(k);
        }
        Set<Long> out = new HashSet<>(), done = new HashSet<>();
        for (long first : close) {
            if (!done.add(first)) continue;
            Set<Long> cave = new HashSet<>(Set.of(first));
            Deque<Long> todo = new ArrayDeque<>(cave);
            int count = 0;
            while (!todo.isEmpty()) {
                long k = todo.poll();
                count += torches.get(k);
                for (long n : around(k, STEP)) if (close.contains(n) && done.add(n)) { cave.add(n); todo.add(n); }
            }
            if (count < MANY) continue;
            for (int i = 0; i < 2; i++)   // the edges, and the first part of what leads there
                for (long k : List.copyOf(cave)) for (long n : around(k, STEP)) if (torches.containsKey(n)) cave.add(n);
            out.addAll(filled(cave));
        }
        return out;
    }

    /** Closes holes and gaps of up to 4 chunks: first makes it larger, then takes off as much from the outside. */
    private static Set<Long> filled(Set<Long> cave) {
        Set<Long> larger = new HashSet<>(), out = new HashSet<>();
        for (long k : cave) larger.addAll(around(k, STEP));
        for (long k : larger) if (larger.containsAll(around(k, STEP))) out.add(k);
        return out;
    }

    /** A chunk and those up to some chunks away. */
    private static List<Long> around(long k, int distance) {
        List<Long> out = new java.util.ArrayList<>();
        for (int dx = -distance; dx <= distance; dx++)
            for (int dz = -distance; dz <= distance; dz++) out.add(Chunks.key(Chunks.x(k) + dx, Chunks.z(k) + dz));
        return out;
    }

    /** The blocks of one chunk, as far as stairways are concerned. */
    static final class Blocks {
        private final Map<Integer, byte[]> sections = new HashMap<>();
        private final int[] cover;
        private int lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;

        /** @param cover the highest block in each column. Only what is below counts */
        Blocks(int[] cover) { this.cover = cover; }

        /** @param blocks 4096 times {@link #SOLID}, {@link #OPEN} or {@link #FLUID} */
        void add(int sectionY, byte[] blocks) {
            sections.put(sectionY, blocks);
            lowest = Math.min(lowest, sectionY * 16);
            highest = Math.max(highest, sectionY * 16 + 15);
        }

        /** What is in the next chunk is unknown, and counts as solid. */
        private byte at(int x, int y, int z) {
            if (x < 0 || z < 0 || x > 15 || z > 15) return SOLID;
            byte[] s = sections.get(y >> 4);
            return s == null ? SOLID : s[(y & 15) << 8 | z << 4 | x];
        }

        /** Whether someone can stand here in a low tunnel. */
        private boolean isStep(int x, int y, int z) {
            if (x < 0 || z < 0 || x > 15 || z > 15 || y >= cover[z << 4 | x]) return false;
            if (at(x, y, z) != OPEN || at(x, y + 1, z) != OPEN || at(x, y - 1, z) != SOLID) return false;
            for (int h = 2; h <= HIGHEST; h++) if (at(x, y + h, z) == SOLID) return true;
            return false;
        }

        private int width(int x, int y, int z, int[] side) {
            int n = 1;
            for (int way = -1; way <= 1; way += 2)
                for (int i = way; Math.abs(i) <= WIDE && at(x + side[0] * i, y, z + side[1] * i) != SOLID; i += way) n++;
            return n;
        }

        /**
         * Whether the torches light a dug stairway: a narrow tunnel that goes down one block with every step or every
         * second step, either straight on or around corners.
         *
         * @param torches {x, y, z}, with x and z in the chunk
         */
        Stairs stairs(List<int[]> torches) {
            Map<Integer, Integer> winding = new HashMap<>();   // the length of the stairway below each step
            int parts = 0;
            boolean part = false;
            for (int[] t : torches) {
                int most = 0;
                for (int x = t[0] - REACH; x <= t[0] + REACH; x++)
                    for (int z = t[2] - REACH; z <= t[2] + REACH; z++)
                        for (int y = t[1] - REACH; y <= t[1] + 1; y++) {
                            if (!isStep(x, y, z)) continue;
                            for (int[] d : SIDES) {
                                int narrow = straight(x, y, z, d, WIDE - 1, 1, 0);
                                most = Math.max(most, narrow);
                                int wide = straight(x, y, z, d, WIDE, 1, 0);
                                int gentle = Math.max(straight(x, y, z, d, WIDE - 1, 2, 0), straight(x, y, z, d, WIDE - 1, 2, 1));
                                if (wide >= STEPS_IF_WIDE || gentle >= STEPS_IF_GENTLE) return Stairs.WHOLE;
                                part |= wide >= STEPS_IF_WIDE / 2 || gentle >= STEPS_IF_GENTLE / 2;
                            }
                            most = Math.max(most, down(x, y, z, winding) + up(x, y, z) - 1);
                            if (most >= STEPS) return Stairs.WHOLE;
                        }
                if (most >= STEPS_OF_PART) parts++;
            }
            return parts >= PARTS ? Stairs.WHOLE : part || parts > 0 ? Stairs.PART : Stairs.NONE;
        }

        /**
         * The number of blocks that a straight stairway through this step is long.
         *
         * @param tread how many blocks it goes forward for each block down
         * @param late  how many of those are behind this one
         */
        private int straight(int x, int y, int z, int[] d, int widest, int tread, int late) {
            if (!narrow(x, y, z, d, widest)) return 0;
            int n = 1;
            for (int way = -1; way <= 1; way += 2)
                for (int i = way; ; i += way) {
                    int down = Math.floorDiv(i + late, tread);
                    if (!isStep(x + d[0] * i, y - down, z + d[1] * i) || !narrow(x + d[0] * i, y - down, z + d[1] * i, d, widest)) break;
                    n++;
                }
            return n;
        }

        private boolean narrow(int x, int y, int z, int[] d, int widest) {
            int[] side = {d[1], d[0]};
            return width(x, y, z, side) <= widest && width(x, y + 1, z, side) <= widest;
        }

        /** Whether the only way on, at the height of the feet, is down the stairs. */
        private boolean isSnug(int x, int y, int z) {
            if (!isStep(x, y, z)) return false;
            int open = 0;
            for (int[] d : SIDES) if (at(x + d[0], y, z + d[1]) != SOLID) open++;
            return open <= 1;
        }

        private int down(int x, int y, int z, Map<Integer, Integer> known) {
            if (!isSnug(x, y, z)) return 0;
            int key = y << 8 | z << 4 | x;   // cannot be the same for two places, because x and z are below 16
            Integer n = known.get(key);
            if (n != null) return n;
            int most = 0;
            for (int[] d : SIDES) if (at(x + d[0], y, z + d[1]) == OPEN) most = Math.max(most, down(x + d[0], y - 1, z + d[1], known));
            known.put(key, most + 1);
            return most + 1;
        }

        private int up(int x, int y, int z) {
            if (!isSnug(x, y, z)) return 0;
            int most = 0;
            if (at(x, y + 2, z) == OPEN)
                for (int[] d : SIDES) most = Math.max(most, up(x + d[0], y + 1, z + d[1]));
            return most + 1;
        }
    }
}
