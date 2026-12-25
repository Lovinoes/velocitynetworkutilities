package de.lovinoes.networkutilitiescommon.database;

import de.lovinoes.networkutilitiescommon.config.DatabaseType;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;

import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Moves the data to another database: with the old connection settings in
 * {@value #FILE} next to config.yml, every table is copied into the new database the first time
 * the proxy starts with it.
 *
 * The old database is only ever read. A table is copied in one transaction and only when it is
 * still empty in the new database, so an interrupted move can simply be started again and never
 * leaves half a table behind or writes over anything newer.
 */
public final class OldDatabase implements AutoCloseable {

    public static final String FILE = "old-database.yml";

    private static final System.Logger LOGGER = System.getLogger(OldDatabase.class.getName());
    private static final int BATCH_SIZE = 1000;

    private final Path file;
    private final DatabaseManager source;
    private final Set<String> asked = new HashSet<>();
    private volatile boolean failed;

    private OldDatabase(Path file, DatabaseManager source) {
        this.file = file;
        this.source = source;
    }

    /** @return empty when there is no {@value #FILE}, which is the normal case */
    public static Optional<OldDatabase> open(Path dataDirectory, ClassLoader resourceLoader) {
        Path file = dataDirectory.resolve(FILE);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        YamlConfig config = YamlConfig.load(dataDirectory, FILE, resourceLoader);
        return Optional.of(new OldDatabase(file, new DatabaseManager(config, dataDirectory)));
    }

    /**
     * Whether any table could not be copied. Players must not be let in then: with the bans still
     * in the old database, nobody would be banned.
     */
    public boolean failed() {
        return failed;
    }

    void copy(String table, DatabaseManager target) {
        asked.add(table.toLowerCase(Locale.ROOT));
        try (Connection from = source.connection(); Connection to = target.connection()) {
            if (!hasTable(from, table)) {
                LOGGER.log(Level.INFO, "{0}: not in the old database, nothing to copy.", table);
                return;
            }
            if (count(to, table) > 0) {
                LOGGER.log(Level.INFO, "{0}: already has data in the new database, left alone.", table);
                return;
            }
            boolean autoCommit = to.getAutoCommit();
            to.setAutoCommit(false);
            // PostgreSQL reads a result in parts only inside a transaction.
            from.setAutoCommit(false);
            try {
                long copied = copyRows(from, to, table);
                long expected = count(from, table);
                long stored = count(to, table);
                if (copied != expected || stored != expected) {
                    throw new SQLException("copied " + copied + " and stored " + stored + " of " + expected + " rows");
                }
                if (target.type() == DatabaseType.POSTGRESQL && copied > 0) {
                    continueNumbering(to, table);
                }
                to.commit();
                LOGGER.log(Level.INFO, "{0}: copied {1} rows from the old database.", table, String.valueOf(copied));
            } catch (SQLException | RuntimeException e) {
                to.rollback();
                throw e;
            } finally {
                to.setAutoCommit(autoCommit);
                from.rollback();
                from.setAutoCommit(true);
            }
        } catch (SQLException | RuntimeException e) {
            failed = true;
            LOGGER.log(Level.ERROR, table + ": could not be copied from the old database. Nothing of it was "
                    + "stored; fix the cause and start again.", e);
        }
    }

    private static long copyRows(Connection from, Connection to, String table) throws SQLException {
        try (Statement select = from.createStatement()) {
            select.setFetchSize(BATCH_SIZE);
            try (ResultSet rows = select.executeQuery("SELECT * FROM " + table)) {
                ResultSetMetaData columns = rows.getMetaData();
                List<String> names = new ArrayList<>();
                for (int i = 1; i <= columns.getColumnCount(); i++) {
                    names.add(columns.getColumnName(i));
                }
                boolean[] isBoolean = booleanColumns(to, table, names);
                String insert = "INSERT INTO " + table + " (" + String.join(", ", names) + ") VALUES ("
                        + String.join(", ", Collections.nCopies(names.size(), "?")) + ")";
                long copied = 0;
                try (PreparedStatement store = to.prepareStatement(insert)) {
                    while (rows.next()) {
                        for (int i = 0; i < isBoolean.length; i++) {
                            if (isBoolean[i]) {
                                // SQLite and MariaDB keep these as numbers, which PostgreSQL refuses.
                                store.setBoolean(i + 1, rows.getBoolean(i + 1));
                            } else {
                                store.setObject(i + 1, rows.getObject(i + 1));
                            }
                        }
                        store.addBatch();
                        if (++copied % BATCH_SIZE == 0) {
                            store.executeBatch();
                        }
                    }
                    store.executeBatch();
                }
                return copied;
            }
        }
    }

    private static boolean[] booleanColumns(Connection connection, String table, List<String> names) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet none = statement.executeQuery("SELECT " + String.join(", ", names) + " FROM " + table + " WHERE 1 = 0")) {
            boolean[] result = new boolean[names.size()];
            for (int i = 0; i < result.length; i++) {
                int type = none.getMetaData().getColumnType(i + 1);
                result[i] = type == Types.BOOLEAN || type == Types.BIT;
            }
            return result;
        }
    }

    /**
     * PostgreSQL does not notice ids that were written by hand and would hand out 1 again. The
     * others continue after the highest one by themselves.
     */
    private static void continueNumbering(Connection connection, String table) throws SQLException {
        try (ResultSet id = connection.getMetaData().getColumns(null, null, table.toLowerCase(Locale.ROOT), "id")) {
            if (!id.next()) {
                return;
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("SELECT setval(pg_get_serial_sequence('" + table + "', 'id'), (SELECT MAX(id) FROM " + table + "))");
        }
    }

    /** Tables in the old database that no plugin asked for during this start. */
    public Set<String> notCopied() {
        Set<String> left = new TreeSet<>();
        try (Connection from = source.connection(); ResultSet tables = tablesOf(from)) {
            while (tables.next()) {
                String table = tables.getString("TABLE_NAME").toLowerCase(Locale.ROOT);
                if (!asked.contains(table)) {
                    left.add(table);
                }
            }
        } catch (SQLException e) {
            LOGGER.log(Level.WARNING, "Could not check whether every table was copied.", e);
        }
        return left;
    }

    private static ResultSet tablesOf(Connection connection) throws SQLException {
        return connection.getMetaData().getTables(connection.getCatalog(), null, null, new String[] {"TABLE"});
    }

    private static boolean hasTable(Connection connection, String table) throws SQLException {
        try (ResultSet tables = tablesOf(connection)) {
            while (tables.next()) {
                if (table.equalsIgnoreCase(tables.getString("TABLE_NAME"))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static long count(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            result.next();
            return result.getLong(1);
        }
    }

    /** Everything is copied: puts {@value #FILE} aside, so the next start is an ordinary one. */
    public void finish() {
        Set<String> left = notCopied();
        if (!left.isEmpty()) {
            LOGGER.log(Level.WARNING, "Not copied from the old database: {0}. That is right for tables of other plugins. "
                    + "If one belongs to a network plugin that is missing here or did not start, get it running, rename "
                    + "{1}.done back to {1} and start again. What is copied already is left alone.",
                    String.join(", ", left), FILE);
        }
        try {
            Files.move(file, file.resolveSibling(FILE + ".done"), StandardCopyOption.REPLACE_EXISTING);
            LOGGER.log(Level.INFO, "Moved to the new database. {0} is now {0}.done and can be deleted; the old "
                    + "database was not changed.", FILE);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Everything was copied, but " + FILE + " could not be renamed. Delete it.", e);
        }
    }

    @Override
    public void close() {
        source.close();
    }
}
