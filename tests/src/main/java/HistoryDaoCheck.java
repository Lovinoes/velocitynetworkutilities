import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** /history clear and remove against a real SQLite database. */
public final class HistoryDaoCheck {

    private static final UUID VICTIM = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID OTHER = UUID.fromString("61699b2e-d327-4a01-9f1e-0ea8c3f06bc6");
    private static final long DAY = 86_400_000L;
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.deleteIfExists(dir.resolve("history.db"));
        Files.writeString(dir.resolve("config.yml"), "database:\n  type: SQLITE\n  file: history.db\n",
                StandardCharsets.UTF_8);
        YamlConfig config = YamlConfig.load(dir, "config.yml", new java.net.URLClassLoader(new java.net.URL[0], null));

        try (DatabaseManager database = new DatabaseManager(config, dir)) {
            PunishmentDao dao = new PunishmentDao(database, "network_punishments", "network_player_addresses");
            long now = System.currentTimeMillis();

            Punishment ban = dao.insert(p(VICTIM, PunishmentType.BAN, now - DAY, Punishment.PERMANENT, true, 0)).join();
            Punishment mute = dao.insert(p(VICTIM, PunishmentType.MUTE, now - DAY, now + DAY, true, 0)).join();
            dao.insert(p(VICTIM, PunishmentType.BAN, now - 3 * DAY, now - 2 * DAY, true, 0)).join();
            dao.insert(p(VICTIM, PunishmentType.MUTE, now - 5 * DAY, now + DAY, false, now - 4 * DAY)).join();
            Punishment kick = dao.insert(p(VICTIM, PunishmentType.KICK, now - DAY, Punishment.PERMANENT, true, 0)).join();
            dao.insert(p(VICTIM, PunishmentType.WARN, now - DAY, Punishment.PERMANENT, true, 0)).join();
            dao.insert(p(VICTIM, PunishmentType.BAN, now - 9 * DAY, now - 8 * DAY, false, 0)).join();
            Punishment otherWarn = dao.insert(p(OTHER, PunishmentType.WARN, now - DAY, Punishment.PERMANENT, true, 0)).join();

            PunishmentDao.HistoryCount count = dao.countHistory(VICTIM, now).join();
            expect("7 entries in total", count.total(), 7);
            expect("5 can be deleted: everything but the ban and mute in force", count.clearable(), 5);

            expect("a kick can be removed", dao.removeHistoryEntry(VICTIM, kick.id(), now).join(),
                    PunishmentDao.RemoveResult.REMOVED);
            expect("removing it again finds nothing", dao.removeHistoryEntry(VICTIM, kick.id(), now).join(),
                    PunishmentDao.RemoveResult.NOT_FOUND);
            expect("a ban in force cannot be removed", dao.removeHistoryEntry(VICTIM, ban.id(), now).join(),
                    PunishmentDao.RemoveResult.IN_FORCE);
            expect("a mute in force cannot be removed", dao.removeHistoryEntry(VICTIM, mute.id(), now).join(),
                    PunishmentDao.RemoveResult.IN_FORCE);
            expect("another player's entry is not found under this player",
                    dao.removeHistoryEntry(VICTIM, otherWarn.id(), now).join(), PunishmentDao.RemoveResult.NOT_FOUND);
            expect("a missing id is not found", dao.removeHistoryEntry(VICTIM, 999_999, now).join(),
                    PunishmentDao.RemoveResult.NOT_FOUND);

            PunishmentDao.ClearResult cleared = dao.clearHistory(VICTIM, now).join();
            expect("clear deletes the other 4", cleared.removed(), 4);
            expect("and keeps the 2 in force", cleared.kept(), 2);

            List<Punishment> left = dao.history(VICTIM, 100).join();
            expect("only the ban and mute in force are left",
                    left.stream().map(Punishment::id).sorted().toList(), List.of(ban.id(), mute.id()));
            expect("the ban still bans", dao.findActive(PunishmentType.BAN, VICTIM, now).join().isPresent(), true);
            expect("the mute still mutes", dao.findActive(PunishmentType.MUTE, VICTIM, now).join().isPresent(), true);
            expect("the other player's history is untouched", dao.history(OTHER, 100).join().size(), 1);

            expect("clearing again deletes nothing", dao.clearHistory(VICTIM, now).join().removed(), 0);
            expect("and nothing is clearable", dao.countHistory(VICTIM, now).join().clearable(), 0);

            // Once the mute runs out it can go, without anyone lifting it.
            long later = now + 2 * DAY;
            expect("an expired mute becomes deletable", dao.removeHistoryEntry(VICTIM, mute.id(), later).join(),
                    PunishmentDao.RemoveResult.REMOVED);
            expect("an empty history counts 0", dao.countHistory(UUID.randomUUID(), now).join().total(), 0);
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static Punishment p(UUID victim, PunishmentType type, long created, long expires, boolean active,
                                long revokedAt) {
        return new Punishment(0, type, victim, "Victim", "1.2.3.4", null, "Admin", "reason", created, expires,
                active, revokedAt > 0 ? "Mod" : null, revokedAt);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private HistoryDaoCheck() {
    }
}
