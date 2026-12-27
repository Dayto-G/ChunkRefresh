package local.chunkrefresh;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import java.nio.file.Path;

/** Paper calls this before it opens any world, which is the only safe moment to edit world files. */
public final class ChunkRefreshBootstrap implements PluginBootstrap {
    @Override
    public void bootstrap(BootstrapContext context) {
        switch (PendingUpdate.run(Path.of("").toAbsolutePath(), context.getDataDirectory(), m -> context.getLogger().warn(m))) {
            case NOTHING_PENDING, SKIPPED_UNCHANGED, DONE_TRIM_ONLY -> { }
            case DONE_NEW_JAR -> stop(context, "Update done. The server now stops; start it again to run the new Paper version.");
            case FAILED_PARTWAY -> stop(context, "The server now stops so the world is not opened half-updated.");
        }
    }

    private static void stop(BootstrapContext context, String why) {
        context.getLogger().warn(why);
        System.exit(75);   // not 0, so systemd and panels that restart after a failure also start it again
    }
}
