import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.velocitynetworkutilities.VelocityNetworkUtilitiesPlugin;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Upgrading an SQLite setup moves the database from the old nested path, and loses nothing. */
public final class SqliteMoveCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        String oldConfig = Files.readString(Path.of(args[1], "velocitynetworkutilities.yml"));
        ClassLoader resources = new URLClassLoader(new URL[] {
                Path.of("velocitynetworkutilities/build/resources/main").toUri().toURL()}, null);

        // 1. Unchanged old default: config updated, database moved.
        Path dir = fresh(root.resolve("default"));
        Files.writeString(dir.resolve("config.yml"), oldConfig.replace("type: MARIADB", "type: SQLITE"));
        Files.writeString(dir.resolve("config.yml.defaults"), oldConfig);
        Path legacy = dir.resolve("plugins/VelocityNetworkUtilities/data.db");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "the whole network's data", StandardCharsets.UTF_8);
        Files.writeString(legacy.resolveSibling("data.db-wal"), "wal", StandardCharsets.UTF_8);

        YamlConfig config = YamlConfig.load(dir, "config.yml", resources);
        expect("the old default is updated", config.getString("database.sqlite.file", ""), "data.db");
        move(dir, config);
        expect("the database is at the new place", read(dir.resolve("data.db")), "the whole network's data");
        expect("with its journal", read(dir.resolve("data.db-wal")), "wal");
        expect("and gone from the old one", Files.exists(legacy), false);

        // 2. Nothing is ever moved over an existing database.
        Path both = fresh(root.resolve("both"));
        Files.writeString(both.resolve("config.yml"), oldConfig.replace("type: MARIADB", "type: SQLITE"));
        Files.writeString(both.resolve("config.yml.defaults"), oldConfig);
        Path legacyBoth = both.resolve("plugins/VelocityNetworkUtilities/data.db");
        Files.createDirectories(legacyBoth.getParent());
        Files.writeString(legacyBoth, "old", StandardCharsets.UTF_8);
        Files.writeString(both.resolve("data.db"), "new", StandardCharsets.UTF_8);
        move(both, YamlConfig.load(both, "config.yml", resources));
        expect("an existing database is not overwritten", read(both.resolve("data.db")), "new");
        expect("and the old one is left alone", read(legacyBoth), "old");

        // 3. A path the operator chose is kept, and nothing moves.
        Path custom = fresh(root.resolve("custom"));
        Files.writeString(custom.resolve("config.yml"), oldConfig.replace("type: MARIADB", "type: SQLITE")
                .replace("file: plugins/VelocityNetworkUtilities/data.db", "file: my/own.db"));
        Files.writeString(custom.resolve("config.yml.defaults"), oldConfig);
        YamlConfig customConfig = YamlConfig.load(custom, "config.yml", resources);
        expect("a custom path is kept", customConfig.getString("database.sqlite.file", ""), "my/own.db");
        move(custom, customConfig);
        expect("nothing is created for it", Files.exists(custom.resolve("my/own.db")), false);

        // 4. Not SQLite: nothing happens.
        Path maria = fresh(root.resolve("maria"));
        Files.writeString(maria.resolve("config.yml"), oldConfig);
        Path legacyMaria = maria.resolve("plugins/VelocityNetworkUtilities/data.db");
        Files.createDirectories(legacyMaria.getParent());
        Files.writeString(legacyMaria, "x", StandardCharsets.UTF_8);
        move(maria, YamlConfig.load(maria, "config.yml", resources));
        expect("MariaDB setups are left alone", Files.exists(legacyMaria), true);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void move(Path dir, YamlConfig config) throws Exception {
        VelocityNetworkUtilitiesPlugin plugin = new VelocityNetworkUtilitiesPlugin(null,
                LoggerFactory.getLogger("test"), dir);
        Method method = VelocityNetworkUtilitiesPlugin.class.getDeclaredMethod("moveLegacySqliteFile", YamlConfig.class);
        method.setAccessible(true);
        method.invoke(plugin, config);
    }

    private static Path fresh(Path dir) throws Exception {
        if (Files.exists(dir)) {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
            }
        }
        Files.createDirectories(dir);
        return dir;
    }

    private static String read(Path file) throws Exception {
        return Files.exists(file) ? Files.readString(file) : "<missing>";
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private SqliteMoveCheck() {
    }
}
