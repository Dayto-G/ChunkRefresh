package local.chunkrefresh;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import local.chunkrefresh.Rules.Builds;
import local.chunkrefresh.Rules.Entities;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

/** The levels to choose from, from keeping the most to the least. Everything that differs between them is here. */
enum Level {
    CAREFUL(new Rules(5, 3, Builds.ALL, 1, Entities.ALL), NamedTextColor.GREEN, 0x7ee08f, "keeps the most",
        "keeps the most. Everything balanced keeps, plus explored caves and anywhere players spent 5 minutes."),

    /** Also the numbers in config.yml. Play time also counts far from the player, so an evening in one cave must stay below the minutes. */
    BALANCED(new Rules(120, 1, Builds.CLEAR, 1, Entities.ALL), NamedTextColor.YELLOW, 0xffd23f, "the normal choice",
        "the normal choice. Keeps roads, builds, pets, portals, places where players spent 2 hours, and what you lit with many torches: "
            + "big caves, dug stairways and structures. Other explored caves are renewed."),

    FRESH(new Rules(0, 1, Builds.PORTALS, 0, Entities.PETS), NamedTextColor.RED, 0xff8a7a, "most new land, far bases go!",
        "the most new land. Keeps only your keep list, portals, pets, and where players log out or respawn. Far roads and bases are removed!"),

    /** The numbers in config.yml, if someone changed those. */
    CUSTOM(null, NamedTextColor.AQUA, 0xffffff, "your numbers from config.yml", "your own numbers from config.yml.");

    /** Without {@link #CUSTOM}, which is only there for people who changed their config.yml. */
    static final List<Level> STANDARD = List.of(CAREFUL, BALANCED, FRESH);

    /** Null for {@link #CUSTOM}. */
    final Rules rules;
    final TextColor chatColor;
    final int mapColor;
    final String summary;
    private final String description;

    Level(Rules rules, TextColor chatColor, int mapColor, String summary, String description) {
        this.rules = rules;
        this.chatColor = chatColor;
        this.mapColor = mapColor;
        this.summary = summary;
        this.description = description;
    }

    /** The level with this name, as people type it, or null. */
    static Level of(String name) {
        return Arrays.stream(values()).filter(l -> l.toString().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    /** What it keeps outside the radius, in a few words. */
    String describe() { return this + ": " + description; }

    /** The name as people see and type it. */
    @Override public String toString() { return name().toLowerCase(Locale.ROOT); }
}
