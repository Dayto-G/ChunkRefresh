package local.chunkrefresh;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;

/** A confirmed update around one or more centers ({x, z}, or {x, z, own radius}), saved so the next server start can carry it out. An empty jar means "trim only". */
record Plan(Path world, double[][] centers, double radius, Rules rules, Map<Long, Painting.Mark> painted,
            Path backups, String jar, String newJar, String sha256, String label, String finishedBackup) {

    static Path file(Path dataFolder) { return dataFolder.resolve("pending.properties"); }

    Plan withBackup(Path done) {
        return new Plan(world, centers, radius, rules, painted, backups, jar, newJar, sha256, label, done.toString());
    }

    void save(Path file) throws IOException {
        Properties p = new Properties();
        p.setProperty("world", world.toString());
        p.setProperty("centers", Arrays.stream(centers).map(c -> Arrays.stream(c).mapToObj(Double::toString).collect(Collectors.joining(","))).collect(Collectors.joining(";")));
        p.setProperty("radius", Double.toString(radius));
        p.setProperty("keep-minutes", Double.toString(rules.minutes()));
        p.setProperty("keep-placed", rules.builds().name());
        p.setProperty("placed-buffer", Integer.toString(rules.placedBuffer()));
        p.setProperty("keep-entities", rules.entities().name());
        p.setProperty("buffer", Integer.toString(rules.buffer()));
        p.setProperty("painted", Painting.text(painted));
        p.setProperty("backups", backups.toString());
        p.setProperty("jar", jar);
        p.setProperty("new-jar", newJar);
        p.setProperty("sha256", sha256);
        p.setProperty("label", label);
        p.setProperty("finished-backup", finishedBackup);
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (Writer w = Files.newBufferedWriter(tmp)) { p.store(w, "Delete this file to cancel the update"); }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    static Plan load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) { p.load(r); }
        try {
            // The rules with a default are absent in plans confirmed with version 1.0. Version 1.1 wrote true or false.
            Rules rules = new Rules(Double.parseDouble(get(p, "keep-minutes")), Integer.parseInt(get(p, "buffer")),
                Rules.Builds.valueOf(allOrNone(p.getProperty("keep-placed", "false"))), Integer.parseInt(p.getProperty("placed-buffer", "0")),
                Rules.Entities.valueOf(allOrNone(p.getProperty("keep-entities", "false"))));
            return new Plan(Path.of(get(p, "world")), parseCenters(get(p, "centers")), Double.parseDouble(get(p, "radius")), rules,
                Painting.parse(p.getProperty("painted", "")),
                Path.of(get(p, "backups")), get(p, "jar"), get(p, "new-jar"), get(p, "sha256"), get(p, "label"), get(p, "finished-backup"));
        } catch (IllegalArgumentException e) {
            throw new IOException("damaged " + file.getFileName(), e);
        }
    }

    private static String allOrNone(String value) {
        return value.equals("true") ? "ALL" : value.equals("false") ? "NONE" : value;
    }

    private static double[][] parseCenters(String s) {
        double[][] out = Arrays.stream(s.split(";"))
            .map(c -> Arrays.stream(c.split(",")).mapToDouble(Double::parseDouble).toArray()).toArray(double[][]::new);
        for (double[] c : out) if (c.length != 2 && c.length != 3) throw new IllegalArgumentException("bad centers");
        return out;
    }

    private static String get(Properties p, String key) throws IOException {
        String v = p.getProperty(key);
        if (v == null) throw new IOException("pending.properties has no " + key);
        return v;
    }
}
