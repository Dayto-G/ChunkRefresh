package local.chunkrefresh;

import java.io.IOException;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * What an update installs.
 *
 * @param build null to leave Paper alone
 * @param jar   the jar that starts the server, which the build replaces
 */
record PaperChoice(PaperBuild build, String jar) {
    /** Fails with what the server owner has to know if there is no version to install. */
    static PaperChoice of(ChunkRefresh plugin) throws IOException, InterruptedException {
        FileConfiguration config = plugin.getConfig();
        if (!config.getBoolean("update-paper", true)) return new PaperChoice(null, "");
        String target = config.getString("target-version", ""), running = plugin.getServer().getMinecraftVersion();
        if (!target.matches("\\d+(\\.\\d+)+")) throw new IOException("target-version in config.yml must look like 26.4.1.");
        if (compareVersions(target, running) < 0) throw new IOException("a world cannot go back from " + running + " to " + target + ".");
        String jar = ChunkRefresh.runningJar(ChunkRefresh.serverFolder());
        return new PaperChoice(PaperBuild.newest(target, userAgent(plugin)), jar);
    }

    /** Whether someone has to agree first, because PaperMC does not call this version stable. */
    boolean needsConsent(ChunkRefresh plugin) { return build != null && !build.stable() && !plugin.getConfig().getBoolean("allow-unstable", false); }

    /** Downloads the new Paper, and adds it to the plan. */
    Plan addTo(Plan plan, ChunkRefresh plugin) throws IOException, InterruptedException {
        String name = "paper-" + build.version() + "-" + build.id() + ".jar";
        build.download(plugin.getDataPath().resolve(name), userAgent(plugin));
        return plan.withPaper(build, jar, name);
    }

    private static String userAgent(ChunkRefresh plugin) { return plugin.getConfig().getString("user-agent", "ChunkRefresh/1.0"); }

    static int compareVersions(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (c != 0) return c;
        }
        return 0;
    }
}
