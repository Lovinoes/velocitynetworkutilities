package de.lovinoes.networkutilitiescommon.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool;
import de.lovinoes.networkutilitiescommon.config.DatabaseType;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;

import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

public final class DatabaseManager implements AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(DatabaseManager.class.getName());

    private static final long START_WAIT_MILLIS = 60_000;

    private final DatabaseType type;
    private final HikariDataSource dataSource;
    private final ExecutorService executor;
    private OldDatabase oldDatabase;

    public DatabaseManager(YamlConfig config, Path dataDirectory) {
        this(config, dataDirectory, "database");
    }

    public DatabaseManager(YamlConfig config, Path dataDirectory, String configRoot) {
        this.type = config.getEnum(configRoot + ".type", DatabaseType.POSTGRESQL);
        this.executor = Executors.newFixedThreadPool(
                Math.max(2, config.getInt(configRoot + ".pool.maximum-pool-size", 10)),
                runnable -> {
                    Thread thread = new Thread(runnable, "NetworkUtilities-DB");
                    thread.setDaemon(true);
                    return thread;
                });
        this.dataSource = buildDataSource(config, dataDirectory, configRoot);
    }

    /** Copies from this database, one table at a time, as each table is created. See {@link OldDatabase}. */
    public void copyFrom(OldDatabase oldDatabase) {
        this.oldDatabase = oldDatabase;
    }

    /**
     * Called by everything that owns a table, right after creating it, which is while the proxy
     * starts and before anyone can join. Does nothing unless a move is under way.
     */
    public void copyFromOldDatabase(String table) {
        if (oldDatabase != null) {
            oldDatabase.copy(table, this);
        }
    }

    private HikariDataSource buildDataSource(YamlConfig config, Path dataDirectory, String configRoot) {
        HikariConfig hikariConfig = new HikariConfig();
        // Hikari rejects a pool of zero or fewer by throwing, which would stop the core plugin
        // loading and take every plugin that depends on it with it.
        int maximumPoolSize = Math.max(1, config.getInt(configRoot + ".pool.maximum-pool-size", 10));
        hikariConfig.setMaximumPoolSize(maximumPoolSize);
        hikariConfig.setMinimumIdle(Math.min(maximumPoolSize,
                Math.max(0, config.getInt(configRoot + ".pool.minimum-idle", 2))));
        // Hikari reads 0 as "wait for ever" and throws on anything else under 250, with the same
        // result as a pool of zero.
        long connectionTimeout = config.getLong(configRoot + ".pool.connection-timeout-ms", 8000);
        hikariConfig.setConnectionTimeout(connectionTimeout == 0 ? 0 : Math.max(250, connectionTimeout));
        hikariConfig.setIdleTimeout(config.getLong(configRoot + ".pool.idle-timeout-ms", 600000));
        hikariConfig.setMaxLifetime(config.getLong(configRoot + ".pool.max-lifetime-ms", 1800000));

        switch (type) {
            case POSTGRESQL -> server(hikariConfig, config, configRoot, "org.postgresql.Driver", "postgresql", 5432);
            // Only the MariaDB driver is bundled, and it talks to MySQL servers too. Asking for
            // MySQL's own driver would fail with ClassNotFoundException and stop the plugin.
            case MARIADB, MYSQL -> server(hikariConfig, config, configRoot, "org.mariadb.jdbc.Driver", "mariadb", 3306);
            case SQLITE -> {
                Path file = dataDirectory.resolve(config.getString(configRoot + ".sqlite.file", "data.db")).toAbsolutePath();
                file.getParent().toFile().mkdirs();
                hikariConfig.setDriverClassName("org.sqlite.JDBC");
                hikariConfig.setJdbcUrl("jdbc:sqlite:" + file);
                hikariConfig.setMaximumPoolSize(1);
            }
        }

        try {
            return new HikariDataSource(hikariConfig);
        } catch (HikariPool.PoolInitializationException e) {
            // After a reboot the proxy may well be up before its database.
            LOGGER.log(Level.WARNING, "The database does not answer yet, trying for another " + START_WAIT_MILLIS / 1000
                    + " seconds: " + e.getMessage());
            hikariConfig.setInitializationFailTimeout(START_WAIT_MILLIS);
            return new HikariDataSource(hikariConfig);
        }
    }

    private static void server(HikariConfig hikariConfig, YamlConfig config, String configRoot, String driver,
                               String scheme, int defaultPort) {
        String host = config.getString(configRoot + ".host", "127.0.0.1");
        int port = config.getInt(configRoot + ".port", defaultPort);
        String name = config.getString(configRoot + ".name", "velocity_network");
        String parameters = config.getString(configRoot + ".parameters", "");
        hikariConfig.setDriverClassName(driver);
        hikariConfig.setJdbcUrl("jdbc:" + scheme + "://" + host + ":" + port + "/" + name
                + (parameters.isBlank() ? "" : "?" + parameters));
        hikariConfig.setUsername(config.getString(configRoot + ".username", "root"));
        hikariConfig.setPassword(config.getString(configRoot + ".password", ""));
    }

    /** MySQL's and MariaDB's error for creating an index under a name that is already taken. */
    private static final int DUPLICATE_KEY_NAME = 1061;

    /**
     * Everything but MySQL understands CREATE INDEX IF NOT EXISTS; MySQL rejects the statement
     * outright. So on MySQL and MariaDB the index is simply created, and being told it already
     * exists is the answer wanted on every start after the first. MariaDB reports that the same
     * way, so it does not matter which of the two is really behind either setting.
     */
    public void createIndex(Statement statement, String name, String table, String columns) throws SQLException {
        if (!type.isMySqlFamily()) {
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS " + name + " ON " + table + " (" + columns + ")");
            return;
        }
        try {
            statement.executeUpdate("CREATE INDEX " + name + " ON " + table + " (" + columns + ")");
        } catch (SQLException e) {
            if (e.getErrorCode() != DUPLICATE_KEY_NAME) {
                throw e;
            }
        }
    }

    public DatabaseType type() {
        return type;
    }

    public Connection connection() throws SQLException {
        return dataSource.getConnection();
    }

    /**
     * The returned future completes exceptionally exactly as before on failure (callers that
     * chain on it, or call join()/get(), still see the original exception). This only adds a
     * guaranteed log line, so a caller that never attaches a continuation (a fire-and-forget
     * write) doesn't fail completely silently.
     *
     * Work handed in after {@link #close()} fails the same way, through the future. It is never
     * thrown at the caller, which is usually an event handler with no reason to expect it.
     */
    public <T> CompletableFuture<T> execute(Function<Connection, T> task) {
        CompletableFuture<T> work;
        try {
            work = CompletableFuture.supplyAsync(() -> {
                try (Connection connection = connection()) {
                    return task.apply(connection);
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            }, executor);
        } catch (RejectedExecutionException e) {
            work = CompletableFuture.failedFuture(e);
        }
        return work.whenComplete((result, throwable) -> {
            if (throwable != null) {
                LOGGER.log(Level.ERROR, "Database operation failed", throwable);
            }
        });
    }

    public CompletableFuture<Void> executeVoid(java.util.function.Consumer<Connection> task) {
        return execute(connection -> {
            task.accept(connection);
            return null;
        });
    }

    /**
     * Lets queued work finish before the connections close, so a write made just before shutdown,
     * such as a punishment, is not lost. Gives up after 10 seconds rather than hang the shutdown.
     */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                LOGGER.log(Level.WARNING, "Database work was still running after 10 seconds; closing anyway.");
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        dataSource.close();
    }
}
