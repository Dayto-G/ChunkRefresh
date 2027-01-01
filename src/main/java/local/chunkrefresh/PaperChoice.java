package local.chunkrefresh;

import java.io.IOException;

/**
 * What an update installs.
 *
 * @param build null to leave Paper alone
 * @param jar   the jar that starts the server, which the build replaces
 */
record PaperChoice(PaperBuild build, String jar) {
    /** Whether the server owner lets this plugin update Paper. If not, there is nothing to choose. */
    static boolean allowed(ChunkRefresh plugin) { return plugin.getConfig().getBoolean("update-paper", true); }

    /**
     * Fails with what the server owner has to know if that version cannot be installed.
     *
     * @param version such as 26.4.1, or {@link PaperVersions#KEEP}
     */
    static PaperChoice of(ChunkRefresh plugin, String version) throws IOException, InterruptedException {
        if (version.equals(PaperVersions.KEEP)) return new PaperChoice(null, "");
        if (!allowed(plugin)) throw new IOException("update-paper is false in config.yml, so the version cannot be changed here.");
        String running = plugin.getServer().getMinecraftVersion();
        if (compareVersions(version, running) < 0) throw new IOException("a world cannot go back from " + running + " to " + version + ".");
        String jar = ChunkRefresh.runningJar(ChunkRefresh.serverFolder());
        PaperBuild build = PaperBuild.newest(version, userAgent(plugin));
        if (build == null) throw new IOException("there is no Paper " + version + ".");
        if (!isNewer(build, running, ChunkRefresh.runningBuild()))
            throw new IOException("this server already has the newest Paper " + version + ". To only refresh the map, use "
                + PaperVersions.KEEP + " instead of " + version + ".");
        return new PaperChoice(build, jar);
    }

    static boolean isNewer(PaperBuild build, String running, int runningBuild) {
        int c = compareVersions(build.version(), running);
        return c > 0 || c == 0 && build.id() > runningBuild;
    }

    static boolean isVersion(String word) { return word.matches("\\d{1,9}(\\.\\d{1,9})+"); }

    /** Whether someone has to agree first, because PaperMC does not call this version stable. */
    boolean needsConsent(ChunkRefresh plugin) { return build != null && !build.stable() && !plugin.getConfig().getBoolean("allow-unstable", false); }

    /** Downloads the new Paper, and adds it to the plan. */
    Plan addTo(Plan plan, ChunkRefresh plugin) throws IOException, InterruptedException {
        String name = "paper-" + build.version() + "-" + build.id() + ".jar";
        build.download(plugin.getDataPath().resolve(name), userAgent(plugin));
        return plan.withPaper(build, jar, name);
    }

    static String userAgent(ChunkRefresh plugin) { return plugin.getConfig().getString("user-agent", "ChunkRefresh/1.0"); }

    /** Knows that 26.4-rc-2, which a server can run although nobody can choose it here, comes before 26.4. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("-")[0].split("\\."), y = b.split("-")[0].split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (c != 0) return c;
        }
        return Boolean.compare(!a.contains("-"), !b.contains("-"));
    }
}
