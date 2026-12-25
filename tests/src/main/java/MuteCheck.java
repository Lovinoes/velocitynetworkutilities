import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** A permanent mute under a short one is still found once the short one is over. */
public class MuteCheck {
    public static void main(String[] a) throws Exception {
        Path dir = Path.of(a[0]);
        Files.createDirectories(dir);
        Files.deleteIfExists(dir.resolve("m.db"));
        Files.writeString(dir.resolve("config.yml"), "database:\n  type: SQLITE\n  sqlite:\n    file: m.db\n",
                StandardCharsets.UTF_8);
        try (DatabaseManager db = new DatabaseManager(YamlConfig.load(dir, "config.yml", new java.net.URLClassLoader(new java.net.URL[0], null)), dir)) {
            PunishmentDao dao = new PunishmentDao(db, "p", "a");
            long now = System.currentTimeMillis();
            UUID victim = UUID.randomUUID();
            dao.insert(new Punishment(0, PunishmentType.MUTE, victim, "V", null, null, "A", "r", now - 1000,
                    Punishment.PERMANENT, true, null, 0)).join();
            dao.insert(new Punishment(0, PunishmentType.MUTE, victim, "V", null, null, "A", "r", now, now + 600_000,
                    true, null, 0)).join();
            var both = dao.findAllInForce(PunishmentType.MUTE, victim, now).join();
            var later = dao.findAllInForce(PunishmentType.MUTE, victim, now + 700_000).join();
            boolean ok = both.size() == 2 && both.stream().anyMatch(Punishment::isPermanent)
                    && later.size() == 1 && later.get(0).isPermanent();
            if (!ok) {
                throw new AssertionError(both + " / " + later);
            }
        }
    }
}
