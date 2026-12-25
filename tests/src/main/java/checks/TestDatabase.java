package checks;

import de.lovinoes.networkutilitiescommon.config.DatabaseType;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * An empty database for a check. SQLite, unless AllChecks is running the check again on one of
 * the servers in docker-compose.yml, which it does for every check that opens one of these.
 */
public final class TestDatabase {

    /** Which servers are up: "all" from docker-compose.yml, or some, such as "postgresql,valkey". */
    private static final String SERVERS = String.valueOf(System.getenv("TEST_SERVERS")).toUpperCase(Locale.ROOT);

    private static final AtomicInteger COUNTER = new AtomicInteger();

    public static DatabaseType type = DatabaseType.SQLITE;
    public static boolean used;

    public static DatabaseManager open(Path dir) throws Exception {
        return open(dir, 4);
    }

    /** @param poolSize 1 to have everything run strictly one after another */
    public static DatabaseManager open(Path dir, int poolSize) throws Exception {
        used = true;
        return new DatabaseManager(config(dir, type, "db" + COUNTER.incrementAndGet(), poolSize), dir);
    }

    /** The settings of a new, empty database, as an operator would write them. */
    public static YamlConfig config(Path dir, DatabaseType type, String file, int poolSize) throws Exception {
        String name = "t" + System.nanoTime();
        if (type != DatabaseType.SQLITE) {
            try (Connection connection = DriverManager.getConnection(adminUrl(type), user(type), "test");
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE " + name);
            }
        }
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(file + ".yml"), "database:\n  type: " + type + "\n  host: 127.0.0.1\n  port: "
                + port(type) + "\n  name: " + name + "\n  username: " + user(type) + "\n  password: test\n"
                + "  sqlite:\n    file: " + name + ".db\n  pool:\n    maximum-pool-size: " + poolSize + "\n");
        return YamlConfig.load(dir, file + ".yml", new URLClassLoader(new URL[0], null));
    }

    public static List<DatabaseType> servers() {
        return Stream.of(DatabaseType.POSTGRESQL, DatabaseType.MARIADB, DatabaseType.MYSQL)
                .filter(server -> isUp(server.name()))
                .toList();
    }

    public static boolean isUp(String server) {
        return SERVERS.equals("ALL") || List.of(SERVERS.split(",")).contains(server);
    }

    private static int port(DatabaseType type) {
        return switch (type) {
            case POSTGRESQL -> 15432;
            case MARIADB -> 13306;
            case MYSQL -> 23306;
            case SQLITE -> 0;
        };
    }

    private static String user(DatabaseType type) {
        return type == DatabaseType.POSTGRESQL ? "postgres" : "root";
    }

    private static String adminUrl(DatabaseType type) {
        return type == DatabaseType.POSTGRESQL
                ? "jdbc:postgresql://127.0.0.1:" + port(type) + "/postgres"
                : "jdbc:mariadb://127.0.0.1:" + port(type) + "/?allowPublicKeyRetrieval=true&sslMode=disable";
    }

    private TestDatabase() {
    }
}
