package local.chunkrefresh;

import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import java.nio.file.Path;

/** Paper calls this before it opens any world, which is the only safe moment to edit world files. */
public final class ChunkRefreshBootstrap implements PluginBootstrap {
    @Override
    public void bootstrap(BootstrapContext context) {
        Path server = Path.of("").toAbsolutePath();
        switch (Undo.run(server, context.getDataDirectory(), context.getPluginSource(), ServerBuildInfo.buildInfo().minecraftVersionId(), m -> context.getLogger().warn(m))) {
            case NOTHING_PENDING, SKIPPED_UNCHANGED, WAITING_FOR_OLD_PAPER -> { }
            case DONE -> { return; }
            case DONE_NEW_JAR -> stop(context, "Undo done. The server now stops; start it again to run the old Paper version.");
            case FAILED_PARTWAY -> stop(context, "The server now stops so the world is not opened half-restored.");
        }
        switch (PendingUpdate.run(server, context.getDataDirectory(), m -> context.getLogger().warn(m))) {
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
