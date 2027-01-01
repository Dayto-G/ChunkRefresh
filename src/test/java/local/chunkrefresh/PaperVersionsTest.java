package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class PaperVersionsTest {
    private static final PaperBuild OLD = build("26.3", 279, "STABLE"), ALPHA = build("26.4", 71, "ALPHA"), BETA = build("26.4.1", 102, "BETA");

    private static PaperBuild build(String version, int id, String channel) { return new PaperBuild(version, id, channel, "", ""); }

    /** Such as "KEEP keep-version, RECOMMENDED 26.3". */
    private static String options(String running, int build, PaperBuild... newest) {
        return PaperVersions.options(running, build, Arrays.asList(newest)).stream().map(o -> o.kind() + " " + o.word()).collect(Collectors.joining(", "));
    }

    @Test void recommendsTheNewestStableVersion() {
        assertEquals("KEEP keep-version, STABLE 26.4.2, RECOMMENDED 26.5, UNFINISHED 26.6",
            options("26.3", 279, OLD, build("26.5", 3, "STABLE"), build("26.6", 1, "BETA"), build("26.4.2", 9, "STABLE")));
    }

    @Test void neverRecommendsAnUnfinishedVersion() {
        assertEquals("KEEP keep-version, UNFINISHED 26.4, UNFINISHED 26.4.1", options("26.3", 279, BETA, ALPHA, OLD));
        assertEquals("KEEP keep-version, RECOMMENDED 26.3, UNFINISHED 26.4.1", options("26.3", 230, BETA, OLD));
    }

    @Test void neverOffersToGoBack() {
        assertEquals("KEEP keep-version", options("26.4.1", 102, BETA, ALPHA, OLD));
        assertEquals("KEEP keep-version, UNFINISHED 26.4.1", options("26.4.1", 93, BETA, ALPHA, OLD));
    }

    @Test void leavesOutReleaseCandidates() {
        assertEquals(List.of("26.4.1", "26.4", "26.3"),
            PaperBuild.parseVersions("{\"versions\":{\"26.4\":[\"26.4.1\",\"26.4\",\"26.4-rc-2\"],\"26.3\":[\"26.3\",\"26.3-rc-3\"]}}"));
    }

    @Test void knowsReleaseCandidates() {
        assertTrue(PaperChoice.compareVersions("26.4", "26.4-rc-2") > 0);
        assertTrue(PaperChoice.compareVersions("26.3", "26.4-rc-2") < 0);
        assertEquals(0, PaperChoice.compareVersions("26.4", "26.4"));
    }
}
