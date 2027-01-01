package local.chunkrefresh;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.bukkit.command.CommandSender;

/** Shows and changes the list of areas that always stay. */
final class KeepCommand {
    private final ChunkRefresh plugin;
    private final PreviewCommand previews;

    KeepCommand(ChunkRefresh plugin, PreviewCommand previews) {
        this.plugin = plugin;
        this.previews = previews;
    }

    void list(CommandSender to) {
        plugin.background(to, () -> {
            List<KeepList.Area> areas = KeepList.load(plugin.keepFile());
            if (areas.isEmpty()) to.sendMessage("The keep list is empty.");
            for (int i = 0; i < areas.size(); i++) to.sendMessage((i + 1) + ". " + areas.get(i));
        });
    }

    void add(CommandSender to, KeepList.Area area) {
        plugin.background(to, () -> {
            List<KeepList.Area> areas = KeepList.load(plugin.keepFile());
            areas.add(area);
            save(to, areas, "Always keeping " + area);
        });
    }

    /** @param number as shown in the list, from 1 */
    void remove(CommandSender to, int number) {
        plugin.background(to, () -> {
            List<KeepList.Area> areas = KeepList.load(plugin.keepFile());
            if (number < 1 || number > areas.size()) { to.sendMessage("No area has that number. See /chunkrefresh keep list"); return; }
            KeepList.Area area = areas.remove(number - 1);
            save(to, areas, "No longer keeping " + area);
        });
    }

    private void save(CommandSender to, List<KeepList.Area> areas, String what) throws IOException {
        KeepList.save(plugin.keepFile(), areas);
        previews.forget();   // it no longer matches
        to.sendMessage(what + (Files.exists(Plan.file(plugin.getDataPath()))
            ? ". The update that is already planned does not include this. To change that: /chunkrefresh cancel, then preview and confirm again." : "."));
    }
}
