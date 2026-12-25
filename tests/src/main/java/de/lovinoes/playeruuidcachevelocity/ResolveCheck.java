package de.lovinoes.playeruuidcachevelocity;

import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** PlayerCacheAPI.resolve: the cache, a real account that never joined, a rename, and junk. */
public final class ResolveCheck {

    private static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.deleteIfExists(dir.resolve("r.db"));
        Files.writeString(dir.resolve("config.yml"), "database:\n  type: SQLITE\n  sqlite:\n    file: r.db\n",
                StandardCharsets.UTF_8);
        try (DatabaseManager db = new DatabaseManager(YamlConfig.load(dir, "config.yml", new java.net.URLClassLoader(new java.net.URL[0], null)), dir)) {
            PlayerCacheDao dao = new PlayerCacheDao(db, "uuid_cache");
            PlayerCacheAPI api = new PlayerCacheAPI(dao, new MojangLookupService(Executors.newCachedThreadPool(), 5000));

            UUID steve = UUID.randomUUID();
            api.recordLogin(steve, "Steve_Test").join();
            expect("a cached player is found whatever the case",
                    api.resolve("steve_test").get(10, TimeUnit.SECONDS).map(PlayerRecord::uuid), Optional.of(steve));
            expect("findByUsername too", api.findByUsername("STEVE_TEST").get(10, TimeUnit.SECONDS).isPresent(), true);

            long started = System.nanoTime();
            expect("an impossible name is not looked up", api.resolve("not a name!").get(10, TimeUnit.SECONDS),
                    Optional.empty());
            expect("and returns at once", (System.nanoTime() - started) / 1_000_000 < 1000, true);

            Optional<PlayerRecord> notch = api.resolve("notch").get(15, TimeUnit.SECONDS);
            expect("a real account that never joined is found through Mojang", notch.map(PlayerRecord::uuid),
                    Optional.of(NOTCH));
            expect("with the name as Mojang writes it", notch.map(PlayerRecord::username), Optional.of("Notch"));
            expect("and no history here", notch.map(PlayerRecord::firstJoin), Optional.of(0L));
            expect("findByUsername still only knows players who joined",
                    api.findByUsername("notch").get(15, TimeUnit.SECONDS).isPresent(), false);

            // Notch joined once under an old name: resolving his current name finds that record.
            api.recordLogin(NOTCH, "OldNotchName").join();
            expect("a renamed player is found under their new name",
                    api.resolve("Notch").get(15, TimeUnit.SECONDS).map(PlayerRecord::username),
                    Optional.of("OldNotchName"));
        }
        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private ResolveCheck() {
    }
}
