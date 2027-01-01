package local.chunkrefresh;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Understands what people type after /chunkrefresh, suggests words, and passes it on to the right command. */
final class Commands implements BasicCommand {
    private static final List<String> ACTIONS = List.of("preview", "map", "keep", "unkeep", "confirm", "cancel", "undo", "backups", "status");
    private static final int LARGEST_RADIUS = 30_000_000;
    private static final String MAP_EXAMPLE = "/chunkrefresh map 1500 -300", KEEP_EXAMPLE = "/chunkrefresh keep 200";

    private final ChunkRefresh plugin;
    private final PreviewCommand previews;
    private final ConfirmCommand confirm;
    private final KeepCommand keep;
    private final UndoCommand undo;
    private final BackupsCommand backups;

    Commands(ChunkRefresh plugin, PreviewCommand previews, ConfirmCommand confirm, KeepCommand keep, UndoCommand undo,
             BackupsCommand backups) {
        this.plugin = plugin;
        this.previews = previews;
        this.confirm = confirm;
        this.keep = keep;
        this.undo = undo;
        this.backups = backups;
    }

    /** Something typed wrong. The message tells the person what to type instead. */
    private static final class TypedWrong extends RuntimeException {
        TypedWrong(String message) { super(message); }
    }

    @Override public String permission() { return "chunkrefresh.use"; }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] typed) {
        String last = typed.length == 0 ? "" : lower(typed[typed.length - 1]);
        Stream<String> words = typed.length < 2 ? ACTIONS.stream() : suggest(lower(typed[0]), List.of(typed).subList(1, typed.length)).stream();
        return words.filter(w -> w.startsWith(last)).toList();
    }

    /** @param words what is typed after the action. The last one is not finished */
    private List<String> suggest(String action, List<String> words) {
        int count = words.size();
        return switch (action) {
            case "preview" -> {
                String radius = plugin.getConfig().getString("radius", "1000");
                if (count == 1) yield Stream.concat(Level.STANDARD.stream().map(Level::toString), Stream.of(radius)).toList();
                int afterLevel = startsWithLevel(words) ? count - 1 : count;
                yield afterLevel == 1 ? List.of(radius) : afterLevel == 2 ? List.of("here") : List.of();
            }
            case "map" -> count == 1 ? List.of("picture", "close") : List.of();
            case "confirm" -> {
                PreviewCommand.Last last = previews.last();
                Collection<Level> levels = last == null || !last.canConfirm() ? Level.STANDARD : last.plans().keySet();
                yield count == 1 ? levels.stream().map(Level::toString).toList()
                    : Stream.concat(Stream.of(PaperVersions.KEEP), ConfirmCommand.AGREED.stream()).toList();
            }
            case "undo" -> count == 1 ? List.of("list", "confirm") : count == 2 ? List.of("confirm") : count == 3 ? List.of("later") : List.of();
            case "backups" -> count == 1 ? List.of("delete", "lock", "unlock") : List.of();
            default -> List.of();
        };
    }

    @Override
    public void execute(CommandSourceStack source, String[] typed) {
        CommandSender to = source.getSender();
        try {
            if (typed.length == 0 || !run(to, lower(typed[0]), List.of(typed).subList(1, typed.length))) help(to);
        } catch (TypedWrong e) {
            to.sendMessage(e.getMessage());
        }
    }

    /** @return false if there is no such command */
    private boolean run(CommandSender to, String action, List<String> words) {
        int count = words.size();
        switch (action) {
            case "preview" -> { return preview(to, words); }
            case "map" -> { return map(to, words); }
            case "keep" -> { return keep(to, words); }
            case "unkeep" -> {
                if (count != 1) return false;
                keep.remove(to, whole(words.getFirst(), "/chunkrefresh unkeep 2"));
            }
            case "confirm" -> {
                Set<String> agreed = new HashSet<>();
                words.stream().skip(1).forEach(w -> agreed.add(lower(w)));
                String version = agreed.stream().filter(Commands::isVersionChoice).findFirst().orElse(null);
                agreed.remove(version);
                if (!ConfirmCommand.AGREED.containsAll(agreed)) return false;
                plugin.reloadConfig();   // someone may just have changed allow-unstable
                plugin.background(to, () -> confirm.confirm(to, count == 0 ? null : lower(words.getFirst()), version, agreed));
            }
            case "cancel" -> {
                if (count != 0) return false;
                plugin.cancel(to);
            }
            case "undo" -> { return undo(to, words); }
            case "backups" -> { return backups(to, words); }
            case "status" -> {
                if (count != 0) return false;
                plugin.status(to);
            }
            default -> { return false; }
        }
        return true;
    }

    private boolean preview(CommandSender to, List<String> words) {
        Level level = startsWithLevel(words) ? Level.of(words.getFirst()) : null;   // null for all of them
        List<String> rest = level == null ? words : words.subList(1, words.size());
        if (rest.size() > 3) return false;
        plugin.reloadConfig();
        double radius = rest.isEmpty() ? plugin.getConfig().getDouble("radius", 1000) : radius(rest.getFirst());
        if (!(radius >= 0 && radius <= LARGEST_RADIUS)) throw new TypedWrong("The radius must be a number of blocks, such as 1000.");
        previews.start(to, level, radius, centers(to, rest.subList(Math.min(1, rest.size()), rest.size())));
        return true;
    }

    private static double radius(String word) {
        try {
            return Double.parseDouble(word);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Coordinates from the command, or else from config.yml. Empty means: use the spawns. */
    private List<SpawnFinder.Spot> centers(CommandSender to, List<String> words) {
        if (words.size() == 1) {
            if (!words.getFirst().equalsIgnoreCase("here")) throw new TypedWrong("Give both x and z, such as: /chunkrefresh preview 1000 250 -400");
            if (!inOverworld(to)) throw new TypedWrong("\"here\" only works for a player standing in the overworld.");
            int[] at = standing(to);
            return List.of(new SpawnFinder.Spot(at[0], at[1], "where you stand"));
        }
        try {
            if (words.size() == 2) return List.of(SpawnFinder.Spot.parse(words.get(0) + "," + words.get(1), "from the command"));
            return plugin.getConfig().getStringList("centers").stream().map(s -> SpawnFinder.Spot.parse(s, "config.yml")).toList();
        } catch (IllegalArgumentException e) {
            throw new TypedWrong(e.getMessage());
        }
    }

    private boolean map(CommandSender to, List<String> words) {
        String first = words.isEmpty() ? "" : lower(words.getFirst());
        if (to instanceof Player p && first.equals("close") && words.size() == 1) {
            plugin.walls().close(p);
            return true;
        }
        boolean picture = first.equals("picture");
        List<String> place = picture ? words.subList(1, words.size()) : words;
        if (!place.isEmpty() && place.size() != 2) return false;
        if (to instanceof Player p && !picture) previews.openMap(p, place.isEmpty() ? null : place(to, place, MAP_EXAMPLE, MAP_EXAMPLE));
        else previews.drawPictures(to, place(to, place, MAP_EXAMPLE, MAP_EXAMPLE));
        return true;
    }

    private boolean keep(CommandSender to, List<String> words) {
        if (words.isEmpty()) return false;
        if (words.size() == 1 && words.getFirst().equalsIgnoreCase("list")) {
            keep.list(to);
            return true;
        }
        int radius = whole(words.getFirst(), KEEP_EXAMPLE);
        if (radius < 0 || radius > LARGEST_RADIUS) throw notWhole(KEEP_EXAMPLE);
        int[] at = place(to, words.subList(1, words.size()), KEEP_EXAMPLE, KEEP_EXAMPLE + " 1500 -300");
        keep.add(to, new KeepList.Area(at[0], at[1], radius));
        return true;
    }

    private boolean undo(CommandSender to, List<String> typed) {
        if (typed.size() > 3) return false;
        List<String> words = new ArrayList<>(typed);
        boolean later = words.size() > 1 && removeLast(words, "later"), sure = removeLast(words, "confirm");
        if (words.size() > 1 || later && !sure) throw new TypedWrong("Use: /chunkrefresh undo, or /chunkrefresh undo list");
        String which = words.isEmpty() ? null : words.getFirst();
        if (!sure && "list".equalsIgnoreCase(which)) undo.list(to);
        else if (sure) undo.plan(to, which, later);
        else undo.explain(to, which);
        return true;
    }

    private boolean backups(CommandSender to, List<String> typed) {
        if (typed.isEmpty()) {
            backups.list(to);
            return true;
        }
        List<String> words = new ArrayList<>(typed);
        String action = lower(words.removeFirst());
        boolean sure = action.equals("delete") && words.size() > 1 && removeLast(words, "confirm");
        if (words.size() != 1) throw new TypedWrong("Use: /chunkrefresh backups, or /chunkrefresh backups delete 2");
        String which = words.getFirst();
        switch (action) {
            case "delete" -> backups.delete(to, which, sure);
            case "lock" -> backups.lock(to, which);
            case "unlock" -> backups.unlock(to, which);
            default -> { return false; }
        }
        return true;
    }

    private static boolean removeLast(List<String> words, String word) {
        if (words.isEmpty() || !words.getLast().equalsIgnoreCase(word)) return false;
        words.removeLast();
        return true;
    }

    /** The {x, z} that someone typed, or else where they stand. The examples show how to type it right. */
    private int[] place(CommandSender to, List<String> coordinates, String wholeExample, String placeExample) {
        if (coordinates.size() == 2) return new int[] {whole(coordinates.get(0), wholeExample), whole(coordinates.get(1), wholeExample)};
        if (!coordinates.isEmpty() || !inOverworld(to)) throw new TypedWrong("Stand in the overworld, or give coordinates: " + placeExample);
        return standing(to);
    }

    private boolean inOverworld(CommandSender to) { return to instanceof Player p && p.getWorld().equals(plugin.overworld()); }

    private static int[] standing(CommandSender player) {
        Location at = ((Player) player).getLocation();
        return new int[] {at.getBlockX(), at.getBlockZ()};
    }

    private static int whole(String word, String example) {
        try {
            return Integer.parseInt(word);
        } catch (NumberFormatException e) {
            throw notWhole(example);
        }
    }

    private static TypedWrong notWhole(String example) { return new TypedWrong("Use whole numbers, such as: " + example); }

    private static boolean startsWithLevel(List<String> words) {
        return !words.isEmpty() && Level.STANDARD.stream().anyMatch(l -> l.toString().equalsIgnoreCase(words.getFirst()));
    }

    private static boolean isVersionChoice(String word) { return word.equals(PaperVersions.KEEP) || PaperChoice.isVersion(word); }

    private static String lower(String s) { return s.toLowerCase(Locale.ROOT); }

    private static void help(CommandSender to) {
        to.sendMessage("/chunkrefresh preview [radius] [x z | here] - scan the world and draw a map for each level. Changes nothing");
        to.sendMessage("The level says what stays outside the radius:");
        Level.STANDARD.forEach(l -> to.sendMessage("  " + l.describe()));
        to.sendMessage("/chunkrefresh map [x z] - open the map of the last preview in front of you, to look, paint and choose");
        to.sendMessage("/chunkrefresh map picture [x z] - save one place of it as a picture in full detail");
        to.sendMessage("/chunkrefresh keep <radius> [x z] - always keep an area, by default around you");
        to.sendMessage("/chunkrefresh keep list - show those areas");
        to.sendMessage("/chunkrefresh unkeep <number> - take one off the list");
        to.sendMessage("/chunkrefresh confirm <level> - first asks which Paper version you want, then restarts the server and does it");
        to.sendMessage("/chunkrefresh confirm <level> <version | keep-version> [unstable] [painted] [later] - the same in one go. "
            + "\"later\" waits for the next restart, \"unstable\" also accepts an unfinished Paper version, \"painted\" also removes builds you painted over");
        to.sendMessage("/chunkrefresh cancel - call it off");
        to.sendMessage("/chunkrefresh undo - go back to how the server was before the last update. Explains first, and asks you to confirm");
        to.sendMessage("/chunkrefresh undo list - see all backups you can go back to");
        to.sendMessage("/chunkrefresh backups - see how big each backup is");
        to.sendMessage("/chunkrefresh backups delete <number> - delete one. Asks you to confirm");
        to.sendMessage("/chunkrefresh backups lock | unlock <number> - a locked backup is never deleted, until you unlock it");
        to.sendMessage("/chunkrefresh status - see what is planned for the next restart, and how the last time went");
    }
}
