import checks.TestDatabase;
import de.lovinoes.networkutilitiescommon.chat.ChatSettingsDao;
import de.lovinoes.networkutilitiescommon.config.DatabaseType;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.networkutilitiescommon.database.OldDatabase;
import de.lovinoes.networkutilitiescommon.vanish.NetworkVanishDao;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheDao;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Moving to another database: everything arrives exactly as it was, or nothing does. */
public final class DatabaseMoveCheck {

    private static final int MANY = 100_000;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        // From SQLite to the database under test, and from every server to it.
        List<DatabaseType> sources = new ArrayList<>(List.of(DatabaseType.SQLITE));
        sources.addAll(TestDatabase.servers());
        for (DatabaseType source : sources) {
            System.out.println("== " + source + " to " + TestDatabase.type);
            move(root.resolve(source.name()), source);
        }
        interrupted(root.resolve("interrupted"));
        Fakes.finish();
    }

    private static void move(Path dir, DatabaseType sourceType) throws Exception {
        UUID banned = UUID.randomUUID();
        UUID staff = UUID.randomUUID();
        UUID quiet = UUID.randomUUID();
        long now = System.currentTimeMillis();
        List<Punishment> before;

        YamlConfig old = TestDatabase.config(dir, sourceType, "old", 4);
        try (DatabaseManager source = new DatabaseManager(old, dir)) {
            PunishmentDao punishments = new PunishmentDao(source, "network_punishments", "network_player_addresses");
            punishments.insert(new Punishment(0, PunishmentType.BAN, banned, "Griefer", "1.2.3.4", null, "Console",
                    "Umlaute \u00e4\u00f6\u00fc, quotes ' \" and \ud83d\ude00", now, Punishment.PERMANENT, true, null, 0)).join();
            punishments.insert(new Punishment(0, PunishmentType.MUTE, banned, "Griefer", null, staff, "Mod",
                    "spam", now - 5000, now + 60_000, true, null, 0)).join();
            punishments.revoke(PunishmentType.MUTE, banned, "Mod", now).join();
            punishments.recordAddress(banned, "Griefer", "2001:db8::1", now).join();
            // A gap in the ids, so that "the same ids" is not simply "counted from 1".
            punishments.insert(new Punishment(0, PunishmentType.WARN, staff, "Mod", null, null, "Console", "x", now,
                    0, false, null, 0)).join();
            punishments.removeHistoryEntry(staff, 3, now).join();
            punishments.insert(new Punishment(0, PunishmentType.IP_BAN, banned, "Griefer", "9.9.9.9", null, "Console",
                    "alts", now, Punishment.PERMANENT, true, null, 0)).join();
            before = punishments.history(banned, 100).join();

            new NetworkVanishDao(source, "network_vanish_state").setVanished(staff, true).join();
            new NetworkVanishDao(source, "network_vanish_state").setVanished(banned, false).join();
            new ChatSettingsDao(source, "chat_settings").setMentionSoundDisabled(quiet, true).join();
            new PlayerCacheDao(source, "uuid_cache").recordLogin(banned, "Griefer", 1234L).join();
            manyPlayers(source);
        }

        Files.copy(dir.resolve("old.yml"), dir.resolve(OldDatabase.FILE));
        YamlConfig fresh = TestDatabase.config(dir, TestDatabase.type, "new", 4);
        TestDatabase.used = true;
        ClassLoader none = new URLClassLoader(new URL[0], null);
        try (DatabaseManager target = new DatabaseManager(fresh, dir);
             OldDatabase source = OldDatabase.open(dir, none).orElseThrow()) {
            target.copyFrom(source);
            long start = System.currentTimeMillis();
            PlayerCacheDao players = new PlayerCacheDao(target, "uuid_cache");
            System.out.println("   " + MANY + " rows in " + (System.currentTimeMillis() - start) + " ms");
            PunishmentDao punishments = new PunishmentDao(target, "network_punishments", "network_player_addresses");
            NetworkVanishDao vanish = new NetworkVanishDao(target, "network_vanish_state");
            Fakes.expect("a table nobody asked for yet is named, or a plugin that did not start would lose it",
                    source.notCopied(), Set.of("chat_settings"));
            ChatSettingsDao settings = new ChatSettingsDao(target, "chat_settings");
            Fakes.expect("nothing failed", source.failed(), false);

            Fakes.expect("punishments are the same, ids, text and dates included",
                    punishments.history(banned, 100).join(), before);
            Fakes.expect("the ban is in force", punishments.findActive(PunishmentType.BAN, banned, now).join().isPresent(), true);
            Fakes.expect("the lifted mute is not", punishments.findActive(PunishmentType.MUTE, banned, now).join().isPresent(), false);
            Fakes.expect("the IP ban is in force", punishments.findActiveIpBan("9.9.9.9", now).join().isPresent(), true);
            Fakes.expect("the last address came along", punishments.lastAddress(banned).join().orElse(""), "2001:db8::1");
            Fakes.expect("who is vanished", vanish.loadVanishedPlayers().join(), Set.of(staff));
            Fakes.expect("who switched the mention sound off", settings.loadMentionSoundDisabled().join(), Set.of(quiet));
            Fakes.expect("the player cache", players.findByUsername("griefer").join().orElseThrow().lastLogin(), 1234L);
            Fakes.expect("all " + MANY + " others", count(target, "uuid_cache"), MANY + 1L);

            long highest = before.stream().mapToLong(Punishment::id).max().orElseThrow();
            long next = punishments.insert(new Punishment(0, PunishmentType.WARN, banned, "Griefer", null, null,
                    "Console", "after the move", now, 0, false, null, 0)).join().id();
            Fakes.expect("a new punishment gets an id of its own", next > highest, true);
            Fakes.expect("now nothing is left", source.notCopied(), Set.of());
            source.finish();
        }
        Fakes.expect("the settings are put aside", Files.exists(dir.resolve(OldDatabase.FILE)), false);
        Fakes.expect("so the next start is an ordinary one", OldDatabase.open(dir, none).isEmpty(), true);

        try (DatabaseManager source = new DatabaseManager(old, dir)) {
            Fakes.expect("the old database was not changed",
                    new PunishmentDao(source, "network_punishments", "network_player_addresses").history(banned, 100).join(), before);
        }
    }

    /** A copy that breaks off stores nothing, says so, and works when it is started again. */
    private static void interrupted(Path dir) throws Exception {
        System.out.println("== a copy that fails half way");
        try (DatabaseManager source = new DatabaseManager(TestDatabase.config(dir, DatabaseType.SQLITE, "old", 1), dir)) {
            new ChatSettingsDao(source, "chat_settings");
            source.executeVoid(connection -> insert(connection, "chat_settings", 2500)).join();
        }
        Files.copy(dir.resolve("old.yml"), dir.resolve(OldDatabase.FILE));
        ClassLoader none = new URLClassLoader(new URL[0], null);
        try (DatabaseManager target = new DatabaseManager(TestDatabase.config(dir, TestDatabase.type, "new", 4), dir)) {
            // A table that refuses one row somewhere in the third batch.
            execute(target, "CREATE TABLE chat_settings (uuid VARCHAR(36) PRIMARY KEY, CHECK (uuid <> '" + id(2400) + "'))");
            try (OldDatabase source = OldDatabase.open(dir, none).orElseThrow()) {
                target.copyFrom(source);
                new ChatSettingsDao(target, "chat_settings");
                Fakes.expect("it is reported, so that nobody is let in", source.failed(), true);
                Fakes.expect("and not one row was stored", count(target, "chat_settings"), 0L);
            }
            execute(target, "DROP TABLE chat_settings");
            try (OldDatabase source = OldDatabase.open(dir, none).orElseThrow()) {
                target.copyFrom(source);
                new ChatSettingsDao(target, "chat_settings");
                Fakes.expect("started again it works", source.failed(), false);
                Fakes.expect("with everything there", count(target, "chat_settings"), 2500L);
                new ChatSettingsDao(target, "chat_settings");
                Fakes.expect("and once more copies nothing twice", count(target, "chat_settings"), 2500L);
                Fakes.expect("nor is that a failure", source.failed(), false);
                new NetworkVanishDao(target, "network_vanish_state");
                Fakes.expect("a table the old database never had is no failure", source.failed(), false);
            }
        }
    }

    private static void manyPlayers(DatabaseManager database) {
        database.executeVoid(connection -> {
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO uuid_cache "
                    + "(uuid, username, first_join, last_login, last_logout) VALUES (?, ?, 1, 2, 3)")) {
                connection.setAutoCommit(false);
                for (int i = 0; i < MANY; i++) {
                    insert.setString(1, id(i));
                    insert.setString(2, "p" + i);
                    insert.addBatch();
                    if (i % 5000 == 0) {
                        insert.executeBatch();
                    }
                }
                insert.executeBatch();
                connection.commit();
                connection.setAutoCommit(true);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }).join();
    }

    private static void insert(java.sql.Connection connection, String table, int rows) {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO " + table + " (uuid) VALUES (?)")) {
            connection.setAutoCommit(false);
            for (int i = 0; i < rows; i++) {
                insert.setString(1, id(i));
                insert.addBatch();
            }
            insert.executeBatch();
            connection.commit();
            connection.setAutoCommit(true);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private static String id(int i) {
        return new UUID(0, i).toString();
    }

    private static void execute(DatabaseManager database, String sql) {
        database.executeVoid(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(sql);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }).join();
    }

    private static long count(DatabaseManager database, String table) {
        return database.execute(connection -> {
            try (Statement statement = connection.createStatement();
                 var result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                result.next();
                return result.getLong(1);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }).join();
    }

    private DatabaseMoveCheck() {
    }
}
