import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Runs the real PunishmentDao against a real SQLite database. */
public final class DaoCheck {

    private static final UUID VICTIM = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID OTHER = UUID.fromString("61699b2e-d327-4a01-9f1e-0ea8c3f06bc6");
    private static final UUID OPERATOR = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.deleteIfExists(dir.resolve("moderation.db"));
        Files.writeString(dir.resolve("config.yml"),
                "database:\n  type: SQLITE\n  file: moderation.db\n", StandardCharsets.UTF_8);

        YamlConfig config = YamlConfig.load(dir, "config.yml", new java.net.URLClassLoader(new java.net.URL[0], null));
        try (DatabaseManager database = new DatabaseManager(config, dir)) {
            // Constructing it twice proves CREATE TABLE IF NOT EXISTS and the indexes are
            // re-runnable, which is what every restart does.
            new PunishmentDao(database, "network_punishments", "network_player_addresses");
            PunishmentDao dao = new PunishmentDao(database, "network_punishments", "network_player_addresses");
            System.out.println("   ok schema created, and creating it twice is safe");

            long now = System.currentTimeMillis();
            runChecks(dao, now);
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void runChecks(PunishmentDao dao, long now) {
        // A permanent ban.
        Punishment ban = dao.insert(punishment(PunishmentType.BAN, VICTIM, "Lovinoes", null,
                "griefing", now, Punishment.PERMANENT)).join();
        if (ban.id() <= 0) {
            fail("insert did not return a generated id, got " + ban.id());
        } else {
            System.out.println("   ok insert returned generated id " + ban.id());
        }

        expectPresent("the permanent ban is in force", dao.findActive(PunishmentType.BAN, VICTIM, now).join());
        expectEmpty("a different player is not banned", dao.findActive(PunishmentType.BAN, OTHER, now).join());
        expectEmpty("a ban is not a mute", dao.findActive(PunishmentType.MUTE, VICTIM, now).join());

        // A ban that has already run out must not be in force, and must be tidied away.
        Punishment expired = dao.insert(punishment(PunishmentType.MUTE, OTHER, "Notch", null,
                "spam", now - 10_000, now - 5_000)).join();
        expectEmpty("an expired mute is not in force", dao.findActive(PunishmentType.MUTE, OTHER, now).join());
        List<Punishment> otherHistory = dao.history(OTHER, 10).join();
        if (otherHistory.size() != 1) {
            fail("the expired mute vanished from history");
        } else if (otherHistory.get(0).active()) {
            fail("the expired mute was not deactivated by the lookup");
        } else {
            System.out.println("   ok an expired punishment is deactivated but kept in history");
        }
        if (expired.id() == ban.id()) {
            fail("two punishments were given the same id");
        }

        // A mute that has not run out yet.
        dao.insert(punishment(PunishmentType.MUTE, VICTIM, "Lovinoes", null, "caps", now, now + 600_000)).join();
        Optional<Punishment> mute = dao.findActive(PunishmentType.MUTE, VICTIM, now).join();
        expectPresent("a temporary mute is in force before it expires", mute);
        if (mute.isPresent() && mute.get().isCurrentlyInForce(now + 700_000)) {
            fail("the temporary mute is still in force after its expiry");
        } else {
            System.out.println("   ok the temporary mute expires on the clock");
        }

        // Lifting.
        Optional<Punishment> lifted = dao.revoke(PunishmentType.BAN, VICTIM, "Admin", now).join();
        expectPresent("the ban was lifted", lifted);
        if (lifted.isPresent() && (lifted.get().active() || !"Admin".equals(lifted.get().revokedBy()))) {
            fail("the lifted ban was not recorded correctly: " + lifted.get());
        } else {
            System.out.println("   ok lifting records who did it and clears active");
        }
        expectEmpty("the lifted ban is no longer in force", dao.findActive(PunishmentType.BAN, VICTIM, now).join());
        expectEmpty("lifting the same ban twice does nothing the second time",
                dao.revoke(PunishmentType.BAN, VICTIM, "Admin2", now).join());

        // IP bans.
        dao.insert(punishment(PunishmentType.IP_BAN, VICTIM, "Lovinoes", "203.0.113.7",
                "alt account", now, Punishment.PERMANENT)).join();
        expectPresent("the ip ban matches its address", dao.findActiveIpBan("203.0.113.7", now).join());
        expectEmpty("the ip ban does not match another address", dao.findActiveIpBan("203.0.113.8", now).join());
        expectPresent("the ip ban can be lifted", dao.revokeIpBan("203.0.113.7", "Admin", now).join());
        expectEmpty("the lifted ip ban no longer matches", dao.findActiveIpBan("203.0.113.7", now).join());

        // IPv6 has to fit the column.
        String ipv6 = "2001:0db8:85a3:0000:0000:8a2e:0370:7334";
        dao.insert(punishment(PunishmentType.IP_BAN, OTHER, "Notch", ipv6, "evasion", now, Punishment.PERMANENT)).join();
        expectPresent("an IPv6 address round trips", dao.findActiveIpBan(ipv6, now).join());

        // History, newest first, including lifted and expired entries.
        List<Punishment> history = dao.history(VICTIM, 25).join();
        if (history.size() != 3) {
            fail("expected 3 history entries for the victim, got " + history.size());
        } else {
            System.out.println("   ok history has all 3 entries, lifted ones included");
        }
        for (int i = 1; i < history.size(); i++) {
            if (history.get(i - 1).createdAt() < history.get(i).createdAt()) {
                fail("history is not newest first");
                break;
            }
        }
        if (dao.history(VICTIM, 1).join().size() != 1) {
            fail("the history limit was not applied");
        } else {
            System.out.println("   ok the history limit is applied");
        }

        // Addresses.
        dao.recordAddress(VICTIM, "Lovinoes", "198.51.100.4", now).join();
        expectEquals("the address was stored", dao.lastAddress(VICTIM).join().orElse(null), "198.51.100.4");
        dao.recordAddress(VICTIM, "Lovinoes", "198.51.100.9", now + 1).join();
        expectEquals("recording again updates rather than duplicating",
                dao.lastAddress(VICTIM).join().orElse(null), "198.51.100.9");
        expectEquals("an unknown player has no address", dao.lastAddress(UUID.randomUUID()).join().orElse(null), null);

        // A reason with quotes and MiniMessage in it must survive intact, which is the real
        // test that everything goes through a prepared statement.
        String nasty = "said '); DROP TABLE network_punishments; -- and <red>this</red>";
        dao.insert(punishment(PunishmentType.WARN, VICTIM, "Lovinoes", null, nasty, now, Punishment.PERMANENT)).join();
        List<Punishment> afterNasty = dao.history(VICTIM, 25).join();
        if (afterNasty.isEmpty()) {
            fail("the table is gone, so the reason was not parameterised");
        } else if (afterNasty.stream().noneMatch(entry -> nasty.equals(entry.reason()))) {
            fail("the reason was altered in storage");
        } else {
            System.out.println("   ok a hostile reason is stored verbatim and harmlessly");
        }

        // Punishments issued within the same millisecond must still come back in a stable
        // order, newest first, or a history page would shuffle between viewings.
        List<Punishment> ordered = dao.history(VICTIM, 25).join();
        boolean stable = true;
        for (int i = 1; i < ordered.size(); i++) {
            if (ordered.get(i - 1).createdAt() == ordered.get(i).createdAt()
                    && ordered.get(i - 1).id() < ordered.get(i).id()) {
                stable = false;
                break;
            }
        }
        if (!stable) {
            fail("history is not stably ordered when timestamps are equal");
        } else {
            System.out.println("   ok history is stably ordered even for identical timestamps");
        }
    }

    private static Punishment punishment(PunishmentType type, UUID victim, String name, String address,
                                          String reason, long createdAt, long expiresAt) {
        return new Punishment(0, type, victim, name, address, OPERATOR, "Admin", reason,
                createdAt, expiresAt, type.isRevocable(), null, 0);
    }

    private static void expectPresent(String what, Optional<Punishment> value) {
        if (value.isEmpty()) {
            fail(what + ": expected a punishment, got none");
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void expectEmpty(String what, Optional<Punishment> value) {
        if (value.isPresent()) {
            fail(what + ": expected none, got " + value.get());
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void expectEquals(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            fail(what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private DaoCheck() {
    }
}
