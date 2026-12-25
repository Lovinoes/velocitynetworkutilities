package de.lovinoes.velocitynetworkvotes;

import de.lovinoes.networkutilitiescommon.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/** Every vote, what each player has of them, the vote party, and the rewards still to be paid. */
public final class VoteDao {

    /** What a vote is worth, decided while storing it, in the same transaction. */
    public record Rules(long minGapMillis, boolean streaks, int partyGoal, Collection<UUID> online) {
    }

    /**
     * @param counted false for a vote on the same site too soon after the last one
     * @param party   whether this vote was the one that started a vote party
     */
    public record Stored(boolean counted, boolean party) {
    }

    /** @param streak days in a row, 0 once a day was missed */
    public record Stats(int total, int month, int streak, boolean votedToday) {
        public static final Stats NONE = new Stats(0, 0, 0, false);
    }

    public record Top(String username, int votes) {
    }

    public enum Kind { VOTE, STREAK, PARTY }

    /** @param amount for a streak how many days it is now, otherwise 1 */
    public record Reward(long id, UUID player, Kind kind, int amount) {
    }

    /** The most ids in one query. */
    private static final int CHUNK = 500;

    private final DatabaseManager database;
    private final ZoneId zone;
    private final String log;
    private final String players;
    private final String party;
    private final String rewards;

    /**
     * Rising, and never used twice even with new tables or a clock that was put back, because a
     * backend remembers the highest one it has paid each player and skips everything up to it.
     */
    private final AtomicLong lastRewardId = new AtomicLong();

    public VoteDao(DatabaseManager database, String tablePrefix, ZoneId zone) {
        this.database = database;
        this.zone = zone;
        this.log = tablePrefix + "log";
        this.players = tablePrefix + "players";
        this.party = tablePrefix + "party";
        this.rewards = tablePrefix + "rewards";
        createSchema();
    }

    private void createSchema() {
        database.executeVoid(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + log + " (uuid VARCHAR(36) NOT NULL, "
                        + "service VARCHAR(64) NOT NULL, voted_at BIGINT NOT NULL)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + players + " (uuid VARCHAR(36) PRIMARY KEY, "
                        + "username VARCHAR(16) NOT NULL, total INTEGER NOT NULL, streak INTEGER NOT NULL, "
                        + "last_day BIGINT NOT NULL)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + party + " (id INTEGER PRIMARY KEY, "
                        + "votes INTEGER NOT NULL)");
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS " + rewards + " (id BIGINT PRIMARY KEY, "
                        + "uuid VARCHAR(36) NOT NULL, kind VARCHAR(16) NOT NULL, amount INTEGER NOT NULL)");
                database.createIndex(statement, "idx_" + log + "_player", log, "uuid, voted_at");
                database.createIndex(statement, "idx_" + log + "_time", log, "voted_at");
                database.createIndex(statement, "idx_" + rewards + "_player", rewards, "uuid");
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }).join();
        for (String table : List.of(log, players, party, rewards)) {
            database.copyFromOldDatabase(table);
        }
        lastRewardId.set(database.execute(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet row = statement.executeQuery("SELECT MAX(voted_at) FROM " + log)) {
                // Numbers start at the time of the vote. One vote uses a few, a vote party one per
                // player, so a million is more than the last vote can have used.
                return row.next() ? row.getLong(1) * 1000 + 1_000_000 : 0L;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }).join());
    }

    /** Stores a vote and everything that follows from it, or nothing at all. */
    public CompletableFuture<Stored> store(UUID player, String username, String service, long now, Rules rules) {
        return inTransaction(connection -> {
            if (rules.minGapMillis() > 0 && lastVote(connection, player, service) > now - rules.minGapMillis()) {
                return new Stored(false, false);
            }
            update(connection, "INSERT INTO " + log + " (uuid, service, voted_at) VALUES (?, ?, ?)",
                    player.toString(), service, now);
            addReward(connection, player, Kind.VOTE, 1, now);

            long today = day(now);
            int streak = 1;
            boolean firstToday = true;
            boolean known = false;
            try (PreparedStatement select = prepare(connection, "SELECT streak, last_day FROM " + players
                    + " WHERE uuid = ?", player.toString()); ResultSet row = select.executeQuery()) {
                if (row.next()) {
                    known = true;
                    long lastDay = row.getLong("last_day");
                    firstToday = lastDay != today;
                    if (!firstToday) {
                        streak = row.getInt("streak");
                    } else if (lastDay == today - 1) {
                        streak = row.getInt("streak") + 1;
                    }
                }
            }
            if (known) {
                update(connection, "UPDATE " + players + " SET username = ?, total = total + 1, streak = ?, last_day = ?"
                        + " WHERE uuid = ?", username, streak, today, player.toString());
            } else {
                update(connection, "INSERT INTO " + players + " (uuid, username, total, streak, last_day)"
                        + " VALUES (?, ?, 1, ?, ?)", player.toString(), username, streak, today);
            }
            if (rules.streaks() && firstToday) {
                addReward(connection, player, Kind.STREAK, streak, now);
            }
            return new Stored(true, rules.partyGoal() > 0 && countForParty(connection, rules, now));
        });
    }

    private long lastVote(Connection connection, UUID player, String service) throws SQLException {
        try (PreparedStatement select = prepare(connection, "SELECT MAX(voted_at) FROM " + log
                + " WHERE uuid = ? AND service = ?", player.toString(), service); ResultSet row = select.executeQuery()) {
            return row.next() ? row.getLong(1) : 0;
        }
    }

    /** Everyone online gets the party, whoever voted. */
    private boolean countForParty(Connection connection, Rules rules, long now) throws SQLException {
        if (update(connection, "UPDATE " + party + " SET votes = votes + 1 WHERE id = 1") == 0) {
            update(connection, "INSERT INTO " + party + " (id, votes) VALUES (1, 1)");
        }
        if (partyVotes(connection) < rules.partyGoal()) {
            return false;
        }
        update(connection, "UPDATE " + party + " SET votes = 0 WHERE id = 1");
        for (UUID player : rules.online()) {
            addReward(connection, player, Kind.PARTY, 1, now);
        }
        return true;
    }

    private void addReward(Connection connection, UUID player, Kind kind, int amount, long now) throws SQLException {
        long id = lastRewardId.updateAndGet(last -> Math.max(last + 1, now * 1000));
        update(connection, "INSERT INTO " + rewards + " (id, uuid, kind, amount) VALUES (?, ?, ?, ?)",
                id, player.toString(), kind.name(), amount);
    }

    /** What these players have not been paid yet, oldest first. */
    public CompletableFuture<List<Reward>> openRewards(Collection<UUID> of) {
        return database.execute(connection -> {
            List<Reward> open = new ArrayList<>();
            for (List<String> ids : chunks(of)) {
                try (PreparedStatement select = prepare(connection, "SELECT id, uuid, kind, amount FROM " + rewards
                        + " WHERE uuid IN (" + marks(ids) + ") ORDER BY id", ids.toArray());
                     ResultSet row = select.executeQuery()) {
                    while (row.next()) {
                        open.add(new Reward(row.getLong("id"), UUID.fromString(row.getString("uuid")),
                                Kind.valueOf(row.getString("kind")), row.getInt("amount")));
                    }
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            }
            return open;
        });
    }

    /** @param player has to be the one it belongs to, or nothing happens */
    public CompletableFuture<Void> rewardPaid(long id, UUID player) {
        return database.executeVoid(connection -> {
            try {
                update(connection, "DELETE FROM " + rewards + " WHERE id = ? AND uuid = ?", id, player.toString());
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    public CompletableFuture<Integer> partyVotes() {
        return database.execute(connection -> {
            try {
                return partyVotes(connection);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private int partyVotes(Connection connection) throws SQLException {
        try (PreparedStatement select = prepare(connection, "SELECT votes FROM " + party + " WHERE id = 1");
             ResultSet row = select.executeQuery()) {
            return row.next() ? row.getInt(1) : 0;
        }
    }

    /** Who voted most this month. */
    public CompletableFuture<List<Top>> top(int limit, long now) {
        return database.execute(connection -> {
            List<Top> top = new ArrayList<>();
            try (PreparedStatement select = prepare(connection, "SELECT p.username, COUNT(*) AS votes FROM " + log
                    + " l JOIN " + players + " p ON p.uuid = l.uuid WHERE l.voted_at >= ? GROUP BY p.uuid, p.username"
                    + " ORDER BY votes DESC, p.username LIMIT ?", startOfMonth(now), limit);
                 ResultSet row = select.executeQuery()) {
                while (row.next()) {
                    top.add(new Top(row.getString("username"), row.getInt("votes")));
                }
                return top;
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    /** For players who have never voted there is no entry. */
    public CompletableFuture<Map<UUID, Stats>> stats(Collection<UUID> of, long now) {
        return database.execute(connection -> {
            Map<UUID, Stats> stats = new HashMap<>();
            long today = day(now);
            for (List<String> ids : chunks(of)) {
                List<Object> values = new ArrayList<>(List.of(startOfMonth(now)));
                values.addAll(ids);
                try (PreparedStatement select = prepare(connection, "SELECT p.uuid, p.total, p.streak, p.last_day,"
                        + " (SELECT COUNT(*) FROM " + log + " l WHERE l.uuid = p.uuid AND l.voted_at >= ?) AS month_votes"
                        + " FROM " + players + " p WHERE p.uuid IN (" + marks(ids) + ")", values.toArray());
                     ResultSet row = select.executeQuery()) {
                    while (row.next()) {
                        long lastDay = row.getLong("last_day");
                        stats.put(UUID.fromString(row.getString("uuid")), new Stats(row.getInt("total"),
                                row.getInt("month_votes"), lastDay >= today - 1 ? row.getInt("streak") : 0, lastDay == today));
                    }
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            }
            return stats;
        });
    }

    private long day(long now) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).toEpochDay();
    }

    private long startOfMonth(long now) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).withDayOfMonth(1).atStartOfDay(zone)
                .toInstant().toEpochMilli();
    }

    // ------------------------------------------------------------------------------- helpers

    private interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private <T> CompletableFuture<T> inTransaction(Work<T> work) {
        return database.execute(connection -> {
            try {
                connection.setAutoCommit(false);
                try {
                    T result = work.run(connection);
                    connection.commit();
                    return result;
                } catch (SQLException | RuntimeException e) {
                    connection.rollback();
                    throw e;
                } finally {
                    connection.setAutoCommit(true);
                }
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static PreparedStatement prepare(Connection connection, String sql, Object... values) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        for (int i = 0; i < values.length; i++) {
            statement.setObject(i + 1, values[i]);
        }
        return statement;
    }

    private static int update(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(connection, sql, values)) {
            return statement.executeUpdate();
        }
    }

    private static List<List<String>> chunks(Collection<UUID> players) {
        List<String> ids = players.stream().map(UUID::toString).toList();
        List<List<String>> chunks = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += CHUNK) {
            chunks.add(ids.subList(i, Math.min(ids.size(), i + CHUNK)));
        }
        return chunks;
    }

    private static String marks(List<String> values) {
        return String.join(", ", Collections.nCopies(values.size(), "?"));
    }
}
