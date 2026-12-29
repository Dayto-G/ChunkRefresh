package local.chunkrefresh;

import java.io.File;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Starts the server again in the same process, with the same command. To whatever started it, such as a script, systemd, a
 * panel or Docker, it never stopped, so none of those has to know how to restart it. Only on Linux.
 */
final class SelfStart {
    private static final Path COMMAND = Path.of("/proc/self/cmdline"), PROGRAM = Path.of("/proc/self/exe"), OPEN = Path.of("/proc/self/fd");

    private SelfStart() {}

    /** Whether it can work here, and the owner did not turn it off. */
    static boolean possible(Path dataFolder) {
        File config = dataFolder.resolve("config.yml").toFile();
        return (!config.exists() || YamlConfiguration.loadConfiguration(config).getBoolean("restart-by-itself", true)) && works();
    }

    private static boolean works() {
        try {
            return System.getProperty("os.name", "").equals("Linux") && command().contains("-jar") && Files.isExecutable(PROGRAM.toRealPath())
                && Linker.nativeLinker().defaultLookup().find("execv").isPresent();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static List<String> command() throws IOException {
        String all = new String(Files.readAllBytes(COMMAND), StandardCharsets.ISO_8859_1);   // one byte per letter, so nothing gets lost
        return List.of(all.substring(0, all.length() - 1).split("\0", -1));
    }

    /** Does not return, unless it fails. Only call this once nothing is being saved any more. */
    static void now() throws IOException {
        String program = PROGRAM.toRealPath().toString();
        List<String> command = command();
        Linker linker = Linker.nativeLinker();
        MethodHandle execv = linker.downcallHandle(linker.defaultLookup().findOrThrow("execv"),
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MethodHandle fcntl = linker.downcallHandle(linker.defaultLookup().findOrThrow("fcntl"),
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                Linker.Option.firstVariadicArg(2));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment args = arena.allocate(ValueLayout.ADDRESS, command.size() + 1);   // ends with a null
            for (int i = 0; i < command.size(); i++)
                args.setAtIndex(ValueLayout.ADDRESS, i, arena.allocateFrom(command.get(i), StandardCharsets.ISO_8859_1));
            MemorySegment path = arena.allocateFrom(program);
            // The new server must not inherit open files and connections, only the console.
            for (String fd : OPEN.toFile().list())
                if (Integer.parseInt(fd) > 2) { int ignored = (int) fcntl.invokeExact(Integer.parseInt(fd), 2, 1); }
            int ignored = (int) execv.invokeExact(path, args);
        } catch (Throwable e) {
            throw new IOException("the server could not start itself again", e);
        }
        throw new IOException("the server could not start itself again");
    }

    /** Lets the server start again once it has stopped in the normal way, with everything saved. */
    static void afterStop(Consumer<String> log) {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            pause();   // for the other things that happen at the end, such as writing the log
            try {
                now();
            } catch (IOException | RuntimeException e) {
                log.accept("Start the server by hand, it could not do that itself: " + e);
            }
        }, "ChunkRefresh restart"));
    }

    static void pause() {
        try {
            Thread.sleep(1500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
