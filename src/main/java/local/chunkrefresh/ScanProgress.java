package local.chunkrefresh;

import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;

/** Shows how far a scan is: a bar at the top of a player's screen, or now and then a line of text elsewhere. */
interface ScanProgress extends DoubleConsumer, AutoCloseable {
    @Override default void close() {}

    static ScanProgress bar(Audience player) {
        BossBar bar = BossBar.bossBar(Component.text("Scanning chunks: 0%"), 0, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        player.showBossBar(bar);
        return new ScanProgress() {
            private int shown;

            @Override public void accept(double done) {
                int percent = (int) (done * 100);
                if (percent == shown) return;
                shown = percent;
                bar.name(Component.text("Scanning chunks: " + percent + "%")).progress(percent / 100f);
            }

            @Override public void close() { player.hideBossBar(bar); }
        };
    }

    /** At most one line per interval, so a quick scan prints nothing. */
    static ScanProgress lines(Consumer<String> log, long everyMillis) {
        return new ScanProgress() {
            private long last = System.nanoTime();

            @Override public void accept(double done) {
                long now = System.nanoTime();
                if (done >= 1 || now - last < everyMillis * 1_000_000) return;
                last = now;
                log.accept("Scanning chunks: " + (int) (done * 100) + "%");
            }
        };
    }
}
