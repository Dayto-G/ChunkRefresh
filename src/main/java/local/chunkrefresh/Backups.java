package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** The finished backups of a server, to choose one to go back to. */
final class Backups {
    private static final Pattern NAME = Pattern.compile("(\\d{8}-\\d{6})(-before-undo)?(-\\d+)?");

    /** @param beforeUndo whether an undo made it, instead of an update */
    record Backup(Path folder, String version, boolean beforeUndo) {
        String name() { return folder.getFileName().toString(); }

        /** Such as "29 Dec 2026, 14:44, Minecraft 26.3, before an update". */
        String describe() { return when() + ", Minecraft " + version + ", " + (beforeUndo ? "before an undo" : "before an update"); }

        String when() {
            LocalDateTime t = time();
            return t == null ? name() : t.format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", java.util.Locale.ENGLISH));
        }

        /** Such as " (3 hours ago)", or empty if that is not known. */
        String ago() {
            LocalDateTime t = time();
            long minutes = t == null ? -1 : Duration.between(t, LocalDateTime.now()).toMinutes();
            if (minutes < 0) return "";
            long n = minutes < 120 ? minutes : minutes < 48 * 60 ? minutes / 60 : minutes / 60 / 24;
            return " (" + n + (minutes < 120 ? " minute" : minutes < 48 * 60 ? " hour" : " day") + (n == 1 ? "" : "s") + " ago)";
        }

        private LocalDateTime time() {
            Matcher m = NAME.matcher(name());
            try {
                return m.matches() ? LocalDateTime.parse(m.group(1), DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) : null;
            } catch (java.time.DateTimeException e) {
                return null;   // not a date after all
            }
        }
    }

    private Backups() {}

    /** @param world the world folder, relative to the server. Backups without it, such as those of another server, are left out. Newest first */
    static List<Backup> list(Path folder, Path world) throws IOException {
        List<Backup> out = new ArrayList<>();
        if (!Files.isDirectory(folder)) return out;
        List<Path> all;
        try (Stream<Path> s = Files.list(folder)) { all = s.sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList(); }
        for (Path p : all) {
            Matcher m = NAME.matcher(p.getFileName().toString());
            if (!m.matches()) continue;
            try {
                out.add(new Backup(p, Undo.versionOf(p.resolve(world)), m.group(2) != null));
            } catch (IOException | RuntimeException e) {
                // Not a whole server, so nothing to go back to.
            }
        }
        return out;
    }

    /** @param which a number in the list, from 1, or a name. Null if there is none */
    static Backup find(List<Backup> all, String which) {
        for (int i = 0; i < all.size(); i++) if (which.equals(String.valueOf(i + 1)) || which.equals(all.get(i).name())) return all.get(i);
        return null;
    }
}
