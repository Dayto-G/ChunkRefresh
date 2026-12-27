package local.chunkrefresh;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SpawnFinderTest {
    @TempDir Path plugins;
    private final SpawnFinder finder = new SpawnFinder("world", "11111111-2222-3333-4444-555555555555");

    private List<String> find(String file, String yaml) throws IOException {
        Path f = plugins.resolve(file);
        Files.createDirectories(f.getParent());
        Files.writeString(f, yaml);
        return finder.find(plugins, Set.of("Skipped")).stream().map(s -> s.x() + "," + s.z()).toList();
    }

    @Test void readsEssentialsStyleFile() throws IOException {
        assertEquals(List.of("5000,-201"), find("Essentials/spawn.yml",
            "spawns:\n  default:\n    world: 11111111-2222-3333-4444-555555555555\n    world-name: world\n    x: 5000.5\n    y: 64.0\n    z: -200.5\n"));
    }

    @Test void readsSpawnSectionInAnyConfig() throws IOException {
        assertEquals(List.of("10,20"), find("SetSpawn/config.yml", "spawn:\n  world: world\n  x: 10\n  y: 70\n  z: 20\n"));
    }

    @Test void ignoresOtherWorlds() throws IOException {
        assertEquals(List.of(), find("SetSpawn/config.yml", "spawn:\n  world: world_nether\n  x: 10\n  z: 20\n"));
    }

    @Test void ignoresWarpsMobSpawnersAndSkippedPlugins() throws IOException {
        assertEquals(List.of(), find("Warps/warps.yml", "shop:\n  world: world\n  x: 10\n  z: 20\n"));
        assertEquals(List.of(), find("Mobs/config.yml", "spawner-limit:\n  x: 1\n  z: 2\n"));
        assertEquals(List.of(), find("Skipped/spawn.yml", "x: 1\nz: 2\n"));
    }

    @Test void brokenFilesDoNotStopTheSearch() throws IOException {
        assertEquals(List.of(), find("A/spawn.yml", "x: [1\n"));
        assertEquals(List.of("3,4"), find("B/spawn.yml", "x: 3\nz: 4\n"));
    }

    @Test void coordinatesMustBeNumbers() {
        assertEquals(new SpawnFinder.Spot(5, -7, "a"), SpawnFinder.Spot.parse("5, -7", "a"));
        assertThrows(IllegalArgumentException.class, () -> SpawnFinder.Spot.parse("5", "a"));
        assertThrows(IllegalArgumentException.class, () -> SpawnFinder.Spot.parse("x,1", "a"));
    }
}
