package local.chunkrefresh;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

/** Saves files so that nobody ever finds half a file under the real name. */
final class SafeFiles {
    private SafeFiles() {}

    interface Content { void writeTo(Path file) throws IOException; }

    /** Writes a new file next to it first, and then lets that take its place. */
    static void replace(Path file, Content content) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        content.writeTo(tmp);
        force(tmp);
        move(tmp, file);
    }

    /** Lets a finished file take the place of another in one step. */
    static void move(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (FileSystemException e) {
            if (!Files.isRegularFile(file)) throw e;
            // Docker can mount one file by itself. Nothing can take its place then, but its content can change.
            Files.write(file, Files.readAllBytes(tmp));
            force(file);
            Files.setLastModifiedTime(file, Files.getLastModifiedTime(tmp));
            Files.delete(tmp);
        }
    }

    /** Copies a file with its date, and only returns once it is really on the disk. */
    static void copy(Path from, Path to) throws IOException {
        Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING);
        force(to);
    }

    /** Without this, a file can turn out empty if the power goes out shortly after. */
    private static void force(Path file) throws IOException {
        try (FileChannel c = FileChannel.open(file, StandardOpenOption.READ)) { c.force(true); }
    }

    static void save(Path file, Properties p, String comment) throws IOException {
        replace(file, tmp -> { try (Writer w = Files.newBufferedWriter(tmp)) { p.store(w, comment); } });
    }

    static Properties load(Path file) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) { p.load(r); }
        return p;
    }

    static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
            return HexFormat.of().formatHex(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
