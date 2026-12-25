import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Lifting a ban or mute lifts all of them, and IP bans are found through the player. */
public final class RevokeCheck {

    private static final long DAY = 86_400_000L;
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.deleteIfExists(dir.resolve("revoke.db"));
        Files.writeString(dir.resolve("config.yml"), "database:\n  type: SQLITE\n  sqlite:\n    file: revoke.db\n",
                StandardCharsets.UTF_8);
        YamlConfig config = YamlConfig.load(dir, "config.yml", new java.net.URLClassLoader(new java.net.URL[0], null));

        try (DatabaseManager database = new DatabaseManager(config, dir)) {
            PunishmentDao dao = new PunishmentDao(database, "network_punishments", "network_player_addresses");
            long now = System.currentTimeMillis();
            UUID victim = UUID.randomUUID();

            Punishment older = dao.insert(p(victim, PunishmentType.MUTE, "1.1.1.1", now - 2 * DAY, Punishment.PERMANENT)).join();
            Punishment newer = dao.insert(p(victim, PunishmentType.MUTE, "1.1.1.1", now - DAY, now + DAY)).join();
            Punishment ranOut = dao.insert(p(victim, PunishmentType.MUTE, "1.1.1.1", now - 5 * DAY, now - 4 * DAY)).join();

            var lifted = dao.revoke(PunishmentType.MUTE, victim, "Mod", now).join();
            expect("the newest is reported", lifted.map(Punishment::id).orElse(-1L), newer.id());
            expect("no mute is left in force", dao.findActive(PunishmentType.MUTE, victim, now).join().isPresent(), false);
            var history = dao.history(victim, 10).join();
            expect("the older one was lifted too", revokedAt(history, older.id()) > 0, true);
            expect("the one that ran out was left as expired", revokedAt(history, ranOut.id()), 0L);
            expect("lifting again finds nothing", dao.revoke(PunishmentType.MUTE, victim, "Mod", now).join().isEmpty(), true);

            // An IP ban on a player whose address has changed since.
            dao.insert(p(victim, PunishmentType.IP_BAN, "2.2.2.2", now, Punishment.PERMANENT)).join();
            dao.recordAddress(victim, "Victim", "3.3.3.3", now).join();
            expect("the old address is still banned", dao.findActiveIpBan("2.2.2.2", now).join().isPresent(), true);
            expect("the IP ban is found through the player", dao.revoke(PunishmentType.IP_BAN, victim, "Mod", now).join()
                    .isPresent(), true);
            expect("and the old address is free", dao.findActiveIpBan("2.2.2.2", now).join().isPresent(), false);

            dao.insert(p(null, PunishmentType.IP_BAN, "4.4.4.4", now, Punishment.PERMANENT)).join();
            dao.insert(p(null, PunishmentType.IP_BAN, "4.4.4.4", now, Punishment.PERMANENT)).join();
            expect("a bare address with two bans", dao.revokeIpBan("4.4.4.4", "Mod", now).join().isPresent(), true);
            expect("is free after one unbanip", dao.findActiveIpBan("4.4.4.4", now).join().isPresent(), false);
        }
        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static long revokedAt(java.util.List<Punishment> history, long id) {
        return history.stream().filter(p -> p.id() == id).findFirst().map(Punishment::revokedAt).orElse(-1L);
    }

    private static Punishment p(UUID victim, PunishmentType type, String address, long created, long expires) {
        return new Punishment(0, type, victim, "Victim", address, null, "Admin", "reason", created, expires, true,
                null, 0);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private RevokeCheck() {
    }
}
