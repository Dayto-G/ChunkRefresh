package local.chunkrefresh;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Areas an operator marked with /chunkrefresh keep. Saved in keep.yml as "x,z,radius". */
final class KeepList {
    record Area(int x, int z, int radius) {
        @Override public String toString() { return x + ", " + z + " (" + radius + " blocks)"; }
    }

    private KeepList() {}

    static List<Area> load(File file) throws IOException {
        List<Area> out = new ArrayList<>();
        if (!file.exists()) return out;
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
            if (!yaml.isList("areas")) throw new IllegalArgumentException();
            for (Object o : yaml.getList("areas")) {
                String[] p = String.valueOf(o).split(",");
                if (p.length != 3) throw new IllegalArgumentException();
                out.add(new Area(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim())));
            }
        } catch (InvalidConfigurationException | IllegalArgumentException e) {
            // Never carry on without an area that was meant to be kept.
            throw new IOException(file.getName() + " is damaged. It must look like this, with x, z and the radius of each area: areas: [\"100,-200,64\"]", e);
        }
        return out;
    }

    static void save(File file, List<Area> areas) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("areas", areas.stream().map(a -> a.x + "," + a.z + "," + a.radius).toList());
        yaml.save(file);
    }
}
