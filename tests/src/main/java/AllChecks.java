import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Runs every *Check program one after another and fails if any of them does.
 *
 * Each gets an empty folder of its own as first argument and the oldest published configs, for
 * upgrade checks, as second. A new check only has to end in "Check", have a main method and
 * throw when something is wrong.
 */
public final class AllChecks {

    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[0]);
        String only = args.length > 1 ? args[1] : "";
        deleteTree(work);

        List<String> failed = new ArrayList<>();
        int passed = 0;
        // Quiet while it goes well. The whole output is only worth reading when it does not. Set
        // once, before anything logs, because the logger keeps the stream it first finds.
        PrintStream console = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream captured = new PrintStream(output, true, StandardCharsets.UTF_8);
        System.setOut(captured);
        System.setErr(captured);
        for (String name : names()) {
            if (!name.contains(only)) {
                continue;
            }
            String simple = name.substring(name.lastIndexOf('.') + 1);
            Path dir = Files.createDirectories(work.resolve(simple));
            output.reset();
            long start = System.nanoTime();
            Throwable failure = null;
            try {
                Class.forName(name).getMethod("main", String[].class)
                        .invoke(null, (Object) new String[] {dir.toString(), "tests/old-configs"});
            } catch (InvocationTargetException e) {
                failure = e.getCause();
            } catch (ReflectiveOperationException e) {
                failure = e;
            }
            long millis = (System.nanoTime() - start) / 1_000_000;
            if (failure == null) {
                passed++;
                console.println("ok    " + simple + " (" + millis + " ms)");
            } else {
                failed.add(simple);
                console.println("FAIL  " + simple + " (" + millis + " ms)");
                console.println(output.toString(StandardCharsets.UTF_8));
                failure.printStackTrace(console);
            }
        }

        console.println(passed + " passed, " + failed.size() + " failed" + (failed.isEmpty() ? "" : ": " + failed));
        // Explicitly, since a check may leave a database pool or a timer running.
        System.exit(failed.isEmpty() && passed > 0 ? 0 : 1);
    }

    /** Every *Check class next to this one, wherever the build put them. */
    private static List<String> names() throws Exception {
        URI location = AllChecks.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        Path root = Path.of(location);
        try (Stream<Path> files = Files.walk(root)) {
            return files.map(file -> root.relativize(file).toString())
                    .filter(file -> file.endsWith("Check.class"))
                    .map(file -> file.substring(0, file.length() - ".class".length()).replace(File.separatorChar, '.'))
                    .sorted()
                    .toList();
        }
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> files = Files.walk(root)) {
            files.sorted(Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
        }
    }

    private AllChecks() {
    }
}
