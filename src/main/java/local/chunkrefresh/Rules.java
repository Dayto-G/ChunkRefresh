package local.chunkrefresh;

import java.util.List;
import java.util.Map;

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

    /** The levels to choose from, from keeping the most to the least. */
    static final List<String> LEVELS = List.of("careful", "balanced", "fresh");

    /** The name for the numbers in config.yml, if someone changed those. */
    static final String CUSTOM = "custom";

    private static final Rules CAREFUL = new Rules(5, 3, Builds.ALL, 1, Entities.ALL);
    /** Also the numbers in config.yml. Play time also counts far from the player, so an evening in one cave must stay below the minutes. */
    private static final Rules BALANCED = new Rules(120, 1, Builds.CLEAR, 1, Entities.ALL);
    private static final Rules FRESH = new Rules(0, 1, Builds.PORTALS, 0, Entities.PETS);
    private static final Map<String, Rules> BY_LEVEL = Map.of("careful", CAREFUL, "balanced", BALANCED, "fresh", FRESH);
    /** What config.yml said before version 1.2. */
    private static final Rules OLD_DEFAULT = new Rules(5, 3, Builds.CLEAR, 1, Entities.ALL);

    static Rules of(String level) { return BY_LEVEL.get(level); }

    /** What a level keeps outside the radius, in a few words. */
    static String describe(String level) {
        return switch (level) {
            case "careful" -> "careful: keeps the most. Everything balanced keeps, plus explored caves and anywhere players spent 5 minutes.";
            case "balanced" -> "balanced: the normal choice. Keeps roads, builds, pets, portals, places where players spent 2 hours, and what you lit with many torches: big caves, dug stairways and structures. Other explored caves are renewed.";
            case CUSTOM -> CUSTOM + ": your own numbers from config.yml.";
            default -> "fresh: the most new land. Keeps only your keep list, portals, pets, and where players log out or respawn. Far roads and bases are removed!";
        };
    }

    /** Whether blocks that players placed keep a chunk, and not only portals. */
    boolean looksForBlocks() { return builds == Builds.CLEAR || builds == Builds.ALL; }

    /** Whether these are other numbers than those of the levels. */
    boolean isCustom() { return !BY_LEVEL.containsValue(this); }

    /** A config.yml from before 1.2 still holds the old numbers. Only numbers that someone changed stay in use. */
    Rules fromOldConfig() { return equals(OLD_DEFAULT) ? BALANCED : this; }
}
