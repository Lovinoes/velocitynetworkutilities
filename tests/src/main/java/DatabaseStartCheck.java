import checks.TestDatabase;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.config.DatabaseType;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.velocitynetworkutilities.VelocityNetworkUtilitiesPlugin;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** After a reboot the proxy may be up before its database: it waits, and never opens without it. */
public final class DatabaseStartCheck {

    public static void main(String[] args) throws Exception {
        Path dir = Files.createDirectories(Path.of(args[0]));
        AtomicInteger stopped = new AtomicInteger();
        ProxyServer proxy = Fakes.fake(ProxyServer.class, (method, arguments) -> {
            if (method.equals("shutdown")) {
                stopped.incrementAndGet();
            }
            return null;
        });
        // As when onProxyInitialize has thrown, for whatever reason.
        new VelocityNetworkUtilitiesPlugin(proxy, LoggerFactory.getLogger("test"), dir)
                .onEverythingInitialized(new ProxyInitializeEvent());
        Fakes.expect("without the core plugin the proxy stops", stopped.get(), 1);

        TestDatabase.used = true;
        if (TestDatabase.type != DatabaseType.SQLITE) {
            comesUpLate(dir);
        }
        Fakes.finish();
    }

    private static void comesUpLate(Path dir) throws Exception {
        TestDatabase.config(dir, TestDatabase.type, "late", 2);
        Path file = dir.resolve("late.yml");
        String settings = Files.readString(file);
        int real = Integer.parseInt(settings.replaceAll("(?s).*\\n  port: (\\d+).*", "$1"));
        int port;
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = free.getLocalPort();
        }
        Files.writeString(file, settings.replace("port: " + real, "port: " + port));

        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(3000);
                ServerSocket late = new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"));
                while (true) {
                    Socket client = late.accept();
                    Socket database = new Socket("127.0.0.1", real);
                    Thread.ofVirtual().start(() -> pass(client, database));
                    Thread.ofVirtual().start(() -> pass(database, client));
                }
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        long start = System.nanoTime();
        try (DatabaseManager database = new DatabaseManager(
                YamlConfig.load(dir, "late.yml", new URLClassLoader(new URL[0], null)), dir)) {
            Fakes.expect("it was waited for", (System.nanoTime() - start) / 1_000_000 >= 2500, true);
            Fakes.expect("and then used", database.execute(connection -> true).join(), true);
        }
    }

    private static void pass(Socket from, Socket to) {
        try (from; to) {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch (IOException e) {
            // Closed by either side.
        }
    }

    private DatabaseStartCheck() {
    }
}
