package local.chunkrefresh;

/**
 * What to keep outside the radius.
 *
 * @param minutes      play time from which a chunk is kept, 0 to ignore play time
 * @param buffer       chunks also kept around each kept chunk
 * @param builds       which signs of building keep a chunk
 * @param placedBuffer the buffer for placed blocks, smaller so that one torch does not hold on to a lot of old terrain
 * @param entities     which entities keep a chunk
 */
record Rules(double minutes, int buffer, Builds builds, int placedBuffer, Entities entities) {
    /**
     * CLEAR leaves out what people drop along the way, such as torches in a cave, unless they lit up a big cave or a stairway
     * that they dug. See {@link PlacedBlocks} and {@link LitCaves}.
     */
    enum Builds { NONE, PORTALS, CLEAR, ALL }

    enum Entities { NONE, PETS, ALL }

    /** What config.yml said before version 1.2. */
    private static final Rules OLD_DEFAULT = new Rules(5, 3, Builds.CLEAR, 1, Entities.ALL);

    /** Whether blocks that players placed keep a chunk, and not only portals. */
    boolean looksForBlocks() { return builds == Builds.CLEAR || builds == Builds.ALL; }

    /** Whether these are other numbers than those of the levels. */
    boolean isCustom() { return Level.STANDARD.stream().noneMatch(l -> equals(l.rules)); }

    /** A config.yml from before 1.2 still holds the old numbers. Only numbers that someone changed stay in use. */
    Rules fromOldConfig() { return equals(OLD_DEFAULT) ? Level.BALANCED.rules : this; }
}
