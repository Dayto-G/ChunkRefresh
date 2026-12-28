package local.chunkrefresh;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** Read-only NBT, enough for chunk play time, blocks, structures and player locations. Large arrays are skipped. */
final class Nbt {
    private Nbt() {}

    static Map<String, Object> readFile(Path p) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(p))) { return readRoot(in, null); }
    }

    /** Reads the root compound. With a filter, other top-level tags are skipped. */
    static Map<String, Object> readRoot(InputStream raw, Set<String> only) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(raw));
        if (in.readByte() != 10) throw new IOException("not an NBT compound");
        in.readUTF();
        Map<String, Object> out = new HashMap<>();
        for (int t; (t = in.readByte()) != 0; ) {
            String name = in.readUTF();
            Object v = tag(in, t);
            if (only == null || only.contains(name)) out.put(name, v);
        }
        return out;
    }

    private static Object tag(DataInputStream in, int type) throws IOException {
        return switch (type) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7 -> { in.skipNBytes(in.readInt()); yield null; }
            case 8 -> in.readUTF();
            case 9 -> {
                int t = in.readByte(), n = in.readInt();
                List<Object> l = new ArrayList<>();
                for (int i = 0; i < n; i++) l.add(tag(in, t));
                yield l;
            }
            case 10 -> {
                Map<String, Object> m = new HashMap<>();
                for (int t; (t = in.readByte()) != 0; ) { String k = in.readUTF(); m.put(k, tag(in, t)); }
                yield m;
            }
            case 11 -> {
                int n = in.readInt();
                if (n > 1024) { in.skipNBytes(n * 4L); yield null; }
                int[] a = new int[n];
                for (int i = 0; i < n; i++) a[i] = in.readInt();
                yield a;
            }
            case 12 -> {
                int n = in.readInt();
                if (n > 4096) { in.skipNBytes(n * 8L); yield null; }
                long[] a = new long[n];
                for (int i = 0; i < n; i++) a[i] = in.readLong();
                yield a;
            }
            default -> throw new IOException("bad NBT tag " + type);
        };
    }
}
