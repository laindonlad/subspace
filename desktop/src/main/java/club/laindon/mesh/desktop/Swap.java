package club.laindon.mesh.desktop;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Puts a downloaded version in place once the running one has closed, then starts it. Windows will not
 * replace a jar that is in use, so this runs as a process of its own from a copy of desktop.jar.
 *
 * Java, not Kotlin, so that it needs nothing else on its classpath. Only lib and the files in bin are
 * touched. Renaming bin would fail if a console was sitting in it.
 */
public final class Swap {

    private Swap() { }

    /** pid, home, then the arguments to start the new one with. */
    public static void main(String[] args) throws Exception {
        long pid = Long.parseLong(args[0]);
        Path home = Path.of(args[1]);
        try (PrintWriter log = new PrintWriter(home.resolve("update/update.log").toFile(), "UTF-8")) {
            try {
                var old = ProcessHandle.of(pid);
                if (old.isPresent()) old.get().onExit().get(60, TimeUnit.SECONDS);
                swap(home, 30);
                log.println("Updated");
            } catch (Exception e) {
                e.printStackTrace(log);
            }
        }
        // Whichever version is there now: a hub must not stay down because an update failed.
        List<String> command = new ArrayList<>(List.of(
            Path.of(System.getProperty("java.home"), "bin", "javaw.exe").toString(),
            "-cp", home.resolve("lib") + File.separator + "*", "club.laindon.mesh.desktop.MainKt"));
        command.addAll(Arrays.asList(args).subList(2, args.length));
        new ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    }

    /** From update/subspace. The version it replaces is left in update/lib.old and update/bin.old. */
    static void swap(Path home, int tries) throws IOException, InterruptedException {
        Path fresh = home.resolve("update/subspace");
        Path lib = home.resolve("lib");
        Path bin = home.resolve("bin");
        Path oldLib = home.resolve("update/lib.old");
        Path oldBin = home.resolve("update/bin.old");
        copyFiles(bin, oldBin);
        move(lib, oldLib, tries);
        try {
            move(fresh.resolve("lib"), lib, tries);
            copyFiles(fresh.resolve("bin"), bin);
        } catch (IOException e) {
            if (Files.exists(lib)) move(lib, fresh.resolve("lib"), tries);
            move(oldLib, lib, tries);
            copyFiles(oldBin, bin);
            throw e;
        }
    }

    /** Antivirus and a closing process both hold files for a moment. */
    private static void move(Path from, Path to, int tries) throws IOException, InterruptedException {
        for (int i = 1; ; i++) {
            try {
                Files.move(from, to);
                return;
            } catch (IOException e) {
                if (i >= tries) throw e;
                Thread.sleep(1000);
            }
        }
    }

    private static void copyFiles(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        try (var files = Files.list(from)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                Files.copy(file, to.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
