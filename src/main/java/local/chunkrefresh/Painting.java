package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Chunks that people marked by hand on the map in the game, with undo and redo. Safe to use from several threads. */
final class Painting {
    /**
     * KEEP: stays, whatever the level says. RENEW: goes, but not if there is something of a player in the chunk itself, or
     * if it is within the radius or the keep list. RENEW_ALL: goes even then, except where players log in or respawn.
     */
    enum Mark { KEEP, RENEW, RENEW_ALL }

    private static final int MOST_STEPS = 200;

    private final Map<Long, Mark> marks = new HashMap<>();
    /** What was there before each stroke. A missing mark is a null value. */
    private final Deque<Map<Long, Mark>> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();

    static Path file(Path dataFolder) { return dataFolder.resolve("painted.txt"); }

    synchronized Map<Long, Mark> marks() { return Map.copyOf(marks); }

    synchronized boolean canUndo() { return !undo.isEmpty(); }

    synchronized boolean canRedo() { return !redo.isEmpty(); }

    /**
     * Marks chunks, or takes their mark away.
     *
     * @param mark   null to leave the chunks to the level again
     * @param stroke whether this starts a new stroke; otherwise it becomes part of the last one
     * @return whether anything changed
     */
    synchronized boolean paint(Collection<Long> chunks, Mark mark, boolean stroke) {
        Map<Long, Mark> before = new HashMap<>();
        for (long k : chunks) if (marks.get(k) != mark) before.put(k, set(k, mark));
        if (before.isEmpty()) return false;
        redo.clear();
        if (stroke || undo.isEmpty()) undo.push(before);
        else before.forEach((k, old) -> { if (!undo.peek().containsKey(k)) undo.peek().put(k, old); });
        if (undo.size() > MOST_STEPS) undo.removeLast();
        return true;
    }

    synchronized boolean undo() { return step(undo, redo); }

    synchronized boolean redo() { return step(redo, undo); }

    private boolean step(Deque<Map<Long, Mark>> from, Deque<Map<Long, Mark>> to) {
        if (from.isEmpty()) return false;
        Map<Long, Mark> before = new HashMap<>();
        from.pop().forEach((k, mark) -> before.put(k, set(k, mark)));
        to.push(before);
        return true;
    }

    private Mark set(long k, Mark mark) { return mark == null ? marks.remove(k) : marks.put(k, mark); }

    synchronized void load(Path file) throws IOException {
        if (!Files.exists(file)) return;
        Map<Long, Mark> saved = parse(Files.readString(file));
        marks.clear();
        marks.putAll(saved);
    }

    void save(Path file) throws IOException {
        Map<Long, Mark> now = marks();
        if (now.isEmpty()) { Files.deleteIfExists(file); return; }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, text(now));
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /** As "x,z,KEEP x,z,RENEW", in chunks. */
    static String text(Map<Long, Mark> marks) {
        return marks.entrySet().stream().map(e -> (int) (e.getKey() >> 32) + "," + (int) (long) e.getKey() + "," + e.getValue()).collect(Collectors.joining(" "));
    }

    static Map<Long, Mark> parse(String text) throws IOException {
        Map<Long, Mark> out = new HashMap<>();
        for (String s : text.strip().split("\\s+")) {
            if (s.isEmpty()) continue;
            try {
                String[] part = s.split(",", -1);
                if (part.length != 3) throw new IllegalArgumentException(s);
                out.put(Chunks.key(Integer.parseInt(part[0]), Integer.parseInt(part[1])), Mark.valueOf(part[2]));
            } catch (IllegalArgumentException e) {
                throw new IOException("damaged list of painted chunks", e);
            }
        }
        return out;
    }
}
