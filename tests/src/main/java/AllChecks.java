import checks.TestDatabase;
import de.lovinoes.networkutilitiescommon.config.DatabaseType;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;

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
 * upgrade checks, as second. One that opens a TestDatabase runs again on every database server
 * from docker-compose.yml when TEST_SERVERS is set. A new check only has to end in "Check", have a main method and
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
            TestDatabase.type = DatabaseType.SQLITE;
            TestDatabase.used = false;
            passed += run(name, work, output, console, failed) ? 1 : 0;
            if (TestDatabase.used) {
                for (DatabaseType server : TestDatabase.servers()) {
                    TestDatabase.type = server;
                    passed += run(name, work, output, console, failed) ? 1 : 0;
                }
            }
        }

        console.println(passed + " passed, " + failed.size() + " failed" + (failed.isEmpty() ? "" : ": " + failed));
        // Explicitly, since a check may leave a database pool or a timer running.
        System.exit(failed.isEmpty() && passed > 0 ? 0 : 1);
    }

    private static boolean run(String name, Path work, ByteArrayOutputStream output, PrintStream console,
                               List<String> failed) throws Exception {
        String title = name.substring(name.lastIndexOf('.') + 1)
                + (TestDatabase.type == DatabaseType.SQLITE ? "" : " on " + TestDatabase.type);
        Path dir = Files.createDirectories(work.resolve(title.replace(' ', '-')));
        output.reset();
        // The one thing checks share: whatever the last one put there must not matter.
        new VelocityNetworkAPI(null, new PluginMessagingProvider(), ServerRules.NONE);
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
            console.println("ok    " + title + " (" + millis + " ms)");
            return true;
        }
        failed.add(title);
        console.println("FAIL  " + title + " (" + millis + " ms)");
        console.println(output.toString(StandardCharsets.UTF_8));
        failure.printStackTrace(console);
        return false;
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
