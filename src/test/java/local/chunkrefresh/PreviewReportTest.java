package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import org.junit.jupiter.api.Test;

final class PreviewReportTest {
    private static List<Component> report(boolean hover) {
        PreviewReport r = new PreviewReport(hover);
        r.title(1.5);
        r.places(500, List.of("550, 690 (where you stand)"));
        for (Level l : Level.STANDARD) r.level(new PreviewReport.Outcome(l, 12345, 678, Map.of(PreviewMap.Kind.NEAR, 678), "plugins/ChunkRefresh/preview-" + l + ".png"));
        r.maps("plugins/ChunkRefresh");
        r.paper("Paper 26.4.1 build 93 (BETA)", "26.4.1", List.of("Spawnerino"), "0.3 GB to update-backups");
        r.next(Level.STANDARD, "Paper 26.4.1 is not stable yet (BETA). Best is to wait.");
        return r.lines();
    }

    private static String text(Component c) {
        StringBuilder out = new StringBuilder(c instanceof TextComponent t ? t.content() : "");
        c.children().forEach(child -> out.append(text(child)));
        return out.toString();
    }

    private static List<ClickEvent> clicks(Component c) {
        List<ClickEvent> out = new java.util.ArrayList<>();
        if (c.clickEvent() != null) out.add(c.clickEvent());
        c.children().forEach(child -> out.addAll(clicks(child)));
        return out;
    }

    @Test void fitsInAnOpenedChat() {
        List<Component> lines = report(true);
        assertTrue(lines.size() <= 22, "lines: " + lines.size());
        lines.forEach(l -> assertTrue(text(l).length() <= 70, text(l)));
    }

    @Test void clickingNeverChangesAnything() {
        List<ClickEvent> clicks = report(true).stream().flatMap(l -> clicks(l).stream()).toList();
        assertEquals(5, clicks.size());
        ClickEvent map = ClickEvent.runCommand("/chunkrefresh map");   // only looks
        assertTrue(clicks.contains(map));
        clicks.stream().filter(c -> !c.equals(map)).forEach(c -> assertEquals(ClickEvent.Action.SUGGEST_COMMAND, c.action()));
    }

    @Test void consoleGetsTheDetailsAsText() {
        String all = String.join("\n", report(false).stream().map(PreviewReportTest::text).toList());
        for (String part : List.of("preview-fresh.png", "in the radius 678", "12,345 renewed (95%)", "/chunkrefresh confirm careful | balanced | fresh", "Spawnerino"))
            assertTrue(all.contains(part), part + " in " + all);
    }
}
