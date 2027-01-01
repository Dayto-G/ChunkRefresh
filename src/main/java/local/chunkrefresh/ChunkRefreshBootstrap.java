package local.chunkrefresh;

import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import java.io.IOException;
import java.nio.file.Path;

/** Paper calls this before it opens any world, which is the only safe moment to edit world files. */
public final class ChunkRefreshBootstrap implements PluginBootstrap {
    @Override
    public void bootstrap(BootstrapContext context) {
        Path server = Path.of("").toAbsolutePath();
        switch (Undo.run(server, context.getDataDirectory(), context.getPluginSource(), startJar(server),
            ServerBuildInfo.buildInfo().minecraftVersionId(),
            m -> context.getLogger().warn(m))) {
            case NOTHING_PENDING, SKIPPED_UNCHANGED, WAITING_FOR_OLD_PAPER -> { }
            case DONE -> { return; }
            case DONE_NEW_JAR -> startAgain(context, "Undo done.");
            case FAILED_PARTWAY -> stop(context, "The server now stops so the world is not opened half-restored.");
        }
        switch (PendingUpdate.run(server, context.getDataDirectory(), m -> context.getLogger().warn(m))) {
            case NOTHING_PENDING, SKIPPED_UNCHANGED, DONE_TRIM_ONLY -> { }
            case DONE_NEW_JAR -> startAgain(context, "Update done.");
            case FAILED_PARTWAY -> stop(context, "The server now stops so the world is not opened half-updated.");
        }
    }

    /** The jar that starts this server, or null if it is not in the server folder, such as with some Docker images. */
    private static Path startJar(Path server) {
        try {
            return server.resolve(ChunkRefresh.runningJar(server));
        } catch (IOException e) {
            return null;
        }
    }

    /** The other Paper version has to be started as a new program. */
    private static void startAgain(BootstrapContext context, String done) {
        if (SelfStart.possible(context.getDataDirectory())) {
            context.getLogger().warn(done + " The server now starts again by itself...");
            SelfStart.pause();
            try {
                SelfStart.now();
            } catch (IOException | RuntimeException e) {
                context.getLogger().warn("That did not work: " + e);
            }
        }
        stop(context, done + " The server now stops. START IT ONCE MORE to run the other Paper version.");
    }

    private static void stop(BootstrapContext context, String why) {
        context.getLogger().warn(why);
        System.exit(75);   // not 0, so systemd and panels that restart after a failure also start it again
    }
}
