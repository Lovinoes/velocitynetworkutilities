import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.messaging.RedisMessagingProvider;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The Redis provider against a small stand-in server that speaks just enough of the protocol:
 * a message published on one connection has to come out of the subscription on the other.
 */
public final class RedisCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);

        try (FakeRedis redis = new FakeRedis()) {
            YamlConfig config = config(dir, none, "up.yml", redis.port());
            RedisMessagingProvider provider = new RedisMessagingProvider(config, "messaging.redis");

            List<String> heard = new CopyOnWriteArrayList<>();
            List<String> heardElsewhere = new CopyOnWriteArrayList<>();
            provider.subscribe("vanish:update", (topic, payload) ->
                    heard.add(topic + "=" + new String(payload, StandardCharsets.UTF_8)));
            provider.subscribe("moderation:mute", (topic, payload) ->
                    heardElsewhere.add(new String(payload, StandardCharsets.UTF_8)));
            provider.subscribe("vanish:update", (topic, payload) -> {
                throw new IllegalStateException("a listener that fails");
            });
            provider.start();

            expect("subscribes by pattern under its prefix",
                    redis.subscribed.await(5, TimeUnit.SECONDS) ? redis.pattern : "<never subscribed>", "vnu.*");

            provider.publish("vanish:update", "id|true|Lovinoes".getBytes(StandardCharsets.UTF_8));
            waitFor(heard, 1);
            expect("a published message comes back out of the subscription", heard,
                    List.of("vanish:update=id|true|Lovinoes"));
            Thread.sleep(100);
            expect("published under the prefix", redis.published, List.of("vnu.vanish:update"));
            expect("only to listeners of that topic", heardElsewhere, List.of());

            // The listener above that throws must not have cost the next message.
            provider.publish("vanish:update", "second".getBytes(StandardCharsets.UTF_8));
            provider.publish("moderation:mute", "who".getBytes(StandardCharsets.UTF_8));
            waitFor(heard, 2);
            waitFor(heardElsewhere, 1);
            expect("a failing listener does not stop delivery", heard.size(), 2);
            expect("the other topic reaches its own listener", heardElsewhere, List.of("who"));

            expect("stop does not throw", stops(provider), true);
            expect("the subscription is ended on stop", redis.ended.await(5, TimeUnit.SECONDS), true);
            Thread.sleep(300);
            expect("and it does not subscribe again afterwards", redis.subscriptions, 1);
        }

        // Nothing listening on the port at all.
        int deadPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            deadPort = probe.getLocalPort();
        }
        RedisMessagingProvider down = new RedisMessagingProvider(config(dir, none, "down.yml", deadPort),
                "messaging.redis");
        down.subscribe("vanish:update", (topic, payload) -> { });
        down.start();
        Thread.sleep(500);
        boolean published;
        try {
            down.publish("vanish:update", "x".getBytes(StandardCharsets.UTF_8));
            published = true;
        } catch (RuntimeException e) {
            published = false;
        }
        expect("publishing with Redis down does not throw", published, true);
        expect("stopping with Redis down does not throw", stops(down), true);
        expect("stopping twice does not throw either", stops(down), true);

        // Down at first, then up: it connects by itself, and what is sent then arrives.
        RedisMessagingProvider late = new RedisMessagingProvider(config(dir, none, "late.yml", deadPort), "messaging.redis");
        List<String> heardLate = new CopyOnWriteArrayList<>();
        late.subscribe("vanish:update", (topic, payload) -> heardLate.add(new String(payload, StandardCharsets.UTF_8)));
        late.start();
        Thread.sleep(500);
        long start = System.currentTimeMillis();
        for (int i = 0; i < 1000; i++) {
            late.publish("vanish:update", "lost".getBytes(StandardCharsets.UTF_8));
        }
        expect("1000 messages with it down cost no time", System.currentTimeMillis() - start < 500, true);
        try (FakeRedis redis = new FakeRedis(deadPort)) {
            expect("it connects once it is there", redis.subscribed.await(15, TimeUnit.SECONDS), true);
            Thread.sleep(200);
            late.publish("vanish:update", "now".getBytes(StandardCharsets.UTF_8));
            waitFor(heardLate, 1);
            expect("and delivers", heardLate, List.of("now"));
            expect("stopping it is fine", stops(late), true);
        }

        if (checks.TestDatabase.isUp("VALKEY")) {
            real(dir, none);
        }

        RedisMessagingProvider neverStarted = new RedisMessagingProvider(config(dir, none, "idle.yml", deadPort),
                "messaging.redis");
        expect("stopping one that was never started does not throw", stops(neverStarted), true);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** Two proxies on a real Valkey. */
    private static void real(Path dir, ClassLoader none) throws Exception {
        RedisMessagingProvider one = new RedisMessagingProvider(config(dir, none, "real.yml", 16379), "messaging.redis");
        RedisMessagingProvider two = new RedisMessagingProvider(config(dir, none, "real.yml", 16379), "messaging.redis");
        List<String> heard = new CopyOnWriteArrayList<>();
        two.subscribe("moderation:mute", (topic, payload) -> heard.add(new String(payload, StandardCharsets.UTF_8)));
        one.start();
        two.start();
        Thread.sleep(1000);
        for (int i = 0; i < 1000; i++) {
            one.publish("moderation:mute", ("m" + i).getBytes(StandardCharsets.UTF_8));
        }
        waitFor(heard, 1000);
        expect("a real Valkey delivers every message", heard.size(), 1000);
        expect("in order", heard.equals(java.util.stream.IntStream.range(0, 1000).mapToObj(i -> "m" + i).toList()), true);
        expect("one stops", stops(one), true);
        expect("two stops", stops(two), true);
    }

    private static boolean stops(RedisMessagingProvider provider) {
        try {
            provider.stop();
            return true;
        } catch (Throwable e) {
            e.printStackTrace(System.out);
            return false;
        }
    }

    private static YamlConfig config(Path dir, ClassLoader none, String name, int port) throws IOException {
        Files.writeString(dir.resolve(name), "messaging:\n  redis:\n    host: 127.0.0.1\n    port: " + port
                + "\n    password: \"\"\n    database: 0\n    channel-prefix: \"vnu\"\n");
        return YamlConfig.load(dir, name, none);
    }

    private static void waitFor(List<String> list, int count) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (list.size() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
    }

    private static void expect(String what, Object actual, Object wanted) {
        if (!Objects.equals(actual, wanted)) {
            failures++;
            System.out.println(" FAIL " + what + ": got " + actual + ", wanted " + wanted);
        } else {
            System.out.println("   ok " + what);
        }
    }

    /** Answers +OK to whatever it does not know, and relays PUBLISH to the pattern subscriber. */
    private static final class FakeRedis implements AutoCloseable {

        final ServerSocket server;
        final CountDownLatch subscribed = new CountDownLatch(1);
        final CountDownLatch ended = new CountDownLatch(1);
        final List<String> published = new CopyOnWriteArrayList<>();
        volatile String pattern;
        volatile int subscriptions;
        private volatile OutputStream subscriber;
        private final List<Socket> sockets = new CopyOnWriteArrayList<>();

        FakeRedis() throws IOException {
            this(0);
        }

        FakeRedis(int port) throws IOException {
            server = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
            Thread acceptor = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket socket = server.accept();
                        sockets.add(socket);
                        Thread handler = new Thread(() -> serve(socket), "fake-redis-connection");
                        handler.setDaemon(true);
                        handler.start();
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "fake-redis-accept");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        int port() {
            return server.getLocalPort();
        }

        private void serve(Socket socket) {
            boolean wasSubscriber = false;
            try (socket) {
                InputStream in = new BufferedInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                while (true) {
                    List<String> command = readCommand(in);
                    if (command == null) {
                        break;
                    }
                    String name = command.get(0).toUpperCase(Locale.ROOT);
                    switch (name) {
                        case "PSUBSCRIBE" -> {
                            pattern = command.get(1);
                            subscriptions++;
                            wasSubscriber = true;
                            write(out, push(bulk("psubscribe"), bulk(pattern), ":1\r\n"));
                            subscriber = out;
                            subscribed.countDown();
                        }
                        case "PUNSUBSCRIBE" -> {
                            subscriber = null;
                            write(out, push(bulk("punsubscribe"), bulk(pattern), ":0\r\n"));
                            ended.countDown();
                        }
                        case "PUBLISH" -> {
                            published.add(command.get(1));
                            OutputStream to = subscriber;
                            String prefix = pattern == null ? null : pattern.substring(0, pattern.length() - 1);
                            if (to != null && command.get(1).startsWith(prefix)) {
                                write(to, push(bulk("pmessage"), bulk(pattern), bulk(command.get(1)), bulk(command.get(2))));
                            }
                            write(out, ":1\r\n");
                        }
                        // Protocol 3, which Jedis asks for: a map answers it, and messages of a
                        // subscription arrive as "push" (>) rather than as an array (*).
                        case "HELLO" -> write(out, "%1\r\n" + bulk("proto") + ":3\r\n");
                        case "PING" -> write(out, "+PONG\r\n");
                        default -> write(out, "+OK\r\n");
                    }
                }
            } catch (IOException | RuntimeException e) {
                // The client went away; nothing to do.
            } finally {
                if (wasSubscriber) {
                    subscriber = null;
                    ended.countDown();
                }
            }
        }

        private static synchronized void write(OutputStream out, String text) throws IOException {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        private static String bulk(String value) {
            return "$" + value.getBytes(StandardCharsets.UTF_8).length + "\r\n" + value + "\r\n";
        }

        private static String push(String... parts) {
            return ">" + parts.length + "\r\n" + String.join("", parts);
        }

        private static List<String> readCommand(InputStream in) throws IOException {
            String header = readLine(in);
            if (header == null) {
                return null;
            }
            if (!header.startsWith("*")) {
                throw new IOException("not a command: " + header);
            }
            int count = Integer.parseInt(header.substring(1));
            List<String> parts = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String length = readLine(in);
                if (length == null || !length.startsWith("$")) {
                    throw new IOException("not a bulk string: " + length);
                }
                byte[] bytes = in.readNBytes(Integer.parseInt(length.substring(1)));
                in.readNBytes(2);
                parts.add(new String(bytes, StandardCharsets.UTF_8));
            }
            return parts;
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\r') {
                    in.read();
                    return line.toString(StandardCharsets.UTF_8);
                }
                line.write(c);
            }
            return null;
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (Socket socket : sockets) {
                socket.close();
            }
        }
    }

    private RedisCheck() {
    }
}
