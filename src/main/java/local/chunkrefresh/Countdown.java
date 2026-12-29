package local.chunkrefresh;

import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/** Warns the players and then restarts the server. Use it from the main thread. */
final class Countdown {
    private static final Set<Integer> WARN_AT = Set.of(60, 30, 10, 5, 4, 3, 2, 1);

    private final ChunkRefresh plugin;
    private BukkitTask task;

    Countdown(ChunkRefresh plugin) { this.plugin = plugin; }

    boolean running() { return task != null; }

    void start(int seconds) {
        if (task != null) return;
        Server server = plugin.getServer();
        int[] left = {seconds};
        task = server.getScheduler().runTaskTimer(plugin, () -> {
            if (left[0] > 0) {
                if (left[0] == seconds || WARN_AT.contains(left[0]))
                    server.broadcast(Component.text("The server restarts in " + left[0] + (left[0] == 1 ? " second" : " seconds")
                        + (left[0] == seconds ? ". It is back in a few minutes." : "."), NamedTextColor.GOLD));
                left[0]--;
                return;
            }
            task.cancel();
            SelfStart.afterStop(plugin.getLogger()::severe);
            for (Player p : server.getOnlinePlayers()) p.kick(Component.text("The server restarts. Come back in a few minutes!"));
            server.shutdown();
        }, 0, 20);
    }

    /** @return whether it was running */
    boolean stop() {
        if (task == null) return false;
        task.cancel();
        task = null;
        plugin.getServer().broadcast(Component.text("The restart is called off.", NamedTextColor.GREEN));
        return true;
    }
}
