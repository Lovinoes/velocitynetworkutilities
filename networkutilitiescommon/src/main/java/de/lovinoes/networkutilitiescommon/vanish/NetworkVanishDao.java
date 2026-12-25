package de.lovinoes.networkutilitiescommon.vanish;

import de.lovinoes.networkutilitiescommon.database.DatabaseManager;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * Persists proxy-wide vanish state so it survives proxy restarts and stays consistent across
 * multiple Velocity proxy instances sharing the same database.
 */
public final class NetworkVanishDao {

    private final DatabaseManager databaseManager;
    private final String table;
    private final Object writeLock = new Object();

    public NetworkVanishDao(DatabaseManager databaseManager, String table) {
        this.databaseManager = databaseManager;
        this.table = table;
        createSchema();
    }

    private void createSchema() {
        databaseManager.executeVoid(connection -> {
            String ddl = "CREATE TABLE IF NOT EXISTS " + table + " (uuid VARCHAR(36) PRIMARY KEY, vanished BOOLEAN NOT NULL DEFAULT FALSE)";
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(ddl);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }).join();
        databaseManager.copyFromOldDatabase(table);
    }

    public CompletableFuture<Set<UUID>> loadVanishedPlayers() {
        return databaseManager.execute(connection -> {
            Set<UUID> vanished = new HashSet<>();
            String sql = "SELECT uuid FROM " + table + " WHERE vanished = TRUE";
            try (Statement statement = connection.createStatement(); ResultSet resultSet = statement.executeQuery(sql)) {
                while (resultSet.next()) {
                    try {
                        vanished.add(UUID.fromString(resultSet.getString("uuid")));
                    } catch (RuntimeException e) {
                        // One row edited by hand must not lose everybody else's vanish.
                    }
                }
                return vanished;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    public CompletableFuture<Boolean> isVanished(UUID uuid) {
        return databaseManager.execute(connection -> {
            String sql = "SELECT vanished FROM " + table + " WHERE uuid = ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, uuid.toString());
                try (ResultSet resultSet = statement.executeQuery()) {
                    return resultSet.next() && resultSet.getBoolean("vanished");
                }
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    public CompletableFuture<Void> setVanished(UUID uuid, boolean vanished) {
        return setVanished(uuid, () -> vanished);
    }

    /**
     * Stores whatever {@code current} says at the moment the write actually happens.
     *
     * Writes run on several threads, so two toggles in quick succession could otherwise be
     * stored in the wrong order and leave the older state in the database, to come back after a
     * restart. Reading the state and storing it under one lock means the last write to run
     * always stores the newest state, whichever toggle asked for it.
     */
    public CompletableFuture<Void> setVanished(UUID uuid, BooleanSupplier current) {
        return databaseManager.executeVoid(connection -> {
            String upsert = switch (databaseManager.type()) {
                case POSTGRESQL, SQLITE -> "INSERT INTO " + table + " (uuid, vanished) VALUES (?, ?) " +
                        "ON CONFLICT(uuid) DO UPDATE SET vanished = excluded.vanished";
                case MARIADB, MYSQL -> "INSERT INTO " + table + " (uuid, vanished) VALUES (?, ?) " +
                        "ON DUPLICATE KEY UPDATE vanished = VALUES(vanished)";
            };
            synchronized (writeLock) {
                try (PreparedStatement statement = connection.prepareStatement(upsert)) {
                    statement.setString(1, uuid.toString());
                    statement.setBoolean(2, current.getAsBoolean());
                    statement.executeUpdate();
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }
}
