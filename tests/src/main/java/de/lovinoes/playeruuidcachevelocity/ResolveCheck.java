package de.lovinoes.playeruuidcachevelocity;

import checks.TestDatabase;
import com.sun.net.httpserver.HttpServer;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;

import java.net.InetSocketAddress;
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
        // Stands in for Mojang, which limits how often it is asked and refuses some build machines.
        HttpServer mojang = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mojang.createContext("/", exchange -> {
            boolean known = exchange.getRequestURI().getPath().equalsIgnoreCase("/notch");
            byte[] answer = (known ? "{\"id\":\"" + NOTCH.toString().replace("-", "") + "\",\"name\":\"Notch\"}"
                    : "{\"errorMessage\":\"Couldn't find any profile with that name\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(known ? 200 : 404, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        mojang.start();
        try (DatabaseManager db = TestDatabase.open(dir)) {
            PlayerCacheDao dao = new PlayerCacheDao(db, "uuid_cache");
            PlayerCacheAPI api = new PlayerCacheAPI(dao, new MojangLookupService(
                    Executors.newVirtualThreadPerTaskExecutor(), 5000, "http://127.0.0.1:" + mojang.getAddress().getPort() + "/"));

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

            expect("a name nobody has is not found", api.resolve("nobody_here").get(15, TimeUnit.SECONDS), Optional.empty());

            // Notch joined once under an old name: resolving his current name finds that record.
            api.recordLogin(NOTCH, "OldNotchName").join();
            expect("a renamed player is found under their new name",
                    api.resolve("Notch").get(15, TimeUnit.SECONDS).map(PlayerRecord::username),
                    Optional.of("OldNotchName"));
        } finally {
            mojang.stop(0);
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
