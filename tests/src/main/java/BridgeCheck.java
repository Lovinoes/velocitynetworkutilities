import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelMessageSink;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.lovinoes.velocitynetworkchat.backend.BackendBridge;
import de.lovinoes.velocitynetworkchat.backend.Protocol;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Questions to a backend, the answers it gives, and the ones it must not be able to give. */
public final class BridgeCheck {

    private static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.from("network:chat");
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        BackendBridge bridge = new BackendBridge((ProxyServer) stub(ProxyServer.class),
                LoggerFactory.getLogger("test"), "network:chat", 300);

        Connected alice = connected("Alice");
        Connected bob = connected("Bob");

        // An answer from the right player's backend completes the question.
        CompletableFuture<Optional<Protocol.Showcase>> asked = bridge.showcase(alice.player, Protocol.POSITION);
        long id = requestId(alice.sent.get());
        byte[] answer = de.lovinoes.papernetworkchat.Protocol.showcaseResponse(id, Protocol.POSITION, null, List.of(),
                new de.lovinoes.papernetworkchat.Protocol.Position("world", 1, 2, 3));
        PluginMessageEvent fromAlice = event(alice.connection, answer);
        bridge.onPluginMessage(fromAlice);
        Optional<Protocol.Showcase> result = asked.get(2, TimeUnit.SECONDS);
        expect("an answer from the asked player's backend is accepted",
                result.map(showcase -> showcase.position().x()).orElse(-1), 1);
        expect("and is not passed on to anyone", fromAlice.getResult().isAllowed(), false);

        // Bob's backend answering Alice's question must not be believed.
        CompletableFuture<Optional<Protocol.Showcase>> askedAgain = bridge.showcase(alice.player, Protocol.POSITION);
        long secondId = requestId(alice.sent.get());
        bridge.onPluginMessage(event(bob.connection, de.lovinoes.papernetworkchat.Protocol.showcaseResponse(
                secondId, Protocol.POSITION, null, List.of(),
                new de.lovinoes.papernetworkchat.Protocol.Position("forged", 9, 9, 9))));
        expect("an answer about the wrong player is ignored, and the question times out empty",
                askedAgain.get(2, TimeUnit.SECONDS), Optional.empty());

        // A client writing a well-formed answer on the channel is dropped and never believed.
        CompletableFuture<Optional<Protocol.Showcase>> third = bridge.showcase(alice.player, Protocol.POSITION);
        long thirdId = requestId(alice.sent.get());
        PluginMessageEvent fromClient = new PluginMessageEvent(alice.player, alice.connection, CHANNEL,
                de.lovinoes.papernetworkchat.Protocol.showcaseResponse(thirdId, Protocol.POSITION, null, List.of(),
                        new de.lovinoes.papernetworkchat.Protocol.Position("forged", 6, 6, 6)));
        bridge.onPluginMessage(fromClient);
        expect("a client's message on the channel is not forwarded", fromClient.getResult().isAllowed(), false);
        expect("and is never taken as an answer", third.get(2, TimeUnit.SECONDS), Optional.empty());

        // The wrong type of answer for the question is ignored too.
        CompletableFuture<Optional<List<UUID>>> nearby = bridge.nearby(alice.player, 64);
        long nearbyId = requestId(alice.sent.get());
        bridge.onPluginMessage(event(alice.connection, de.lovinoes.papernetworkchat.Protocol.showcaseResponse(
                nearbyId, Protocol.POSITION, null, List.of(),
                new de.lovinoes.papernetworkchat.Protocol.Position("world", 0, 0, 0))));
        expect("an answer of the wrong type is ignored", nearby.get(2, TimeUnit.SECONDS), Optional.empty());

        // A proper nearby answer.
        CompletableFuture<Optional<List<UUID>>> nearbyAgain = bridge.nearby(alice.player, 64);
        List<UUID> around = List.of(alice.id, bob.id);
        bridge.onPluginMessage(event(alice.connection,
                de.lovinoes.papernetworkchat.Protocol.nearbyResponse(requestId(alice.sent.get()), around)));
        expect("a nearby answer lists who is in range", nearbyAgain.get(2, TimeUnit.SECONDS), Optional.of(around));

        // Silence times out empty, promptly, instead of hanging chat.
        long started = System.nanoTime();
        Optional<Protocol.Showcase> silence = bridge.showcase(alice.player, Protocol.ITEM).get(3, TimeUnit.SECONDS);
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        expect("an unanswered question completes empty", silence, Optional.empty());
        if (waited > 1500) {
            fail("the 300ms timeout took " + waited + "ms");
        } else {
            System.out.println("   ok and it gives up after about the configured timeout (" + waited + "ms)");
        }

        // A player on no server at all is answered at once.
        Player nowhere = player("Nowhere", UUID.randomUUID(), null);
        expect("a player on no server gets an immediate empty answer",
                bridge.showcase(nowhere, Protocol.ITEM).get(1, TimeUnit.SECONDS), Optional.empty());

        // Other channels pass straight through.
        PluginMessageEvent other = new PluginMessageEvent(alice.connection, alice.connection,
                MinecraftChannelIdentifier.from("bungeecord:main"), new byte[0]);
        bridge.onPluginMessage(other);
        expect("another plugin's channel is left alone", other.getResult().isAllowed(), true);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private record Connected(UUID id, Player player, ServerConnection connection, AtomicReference<byte[]> sent) {
    }

    private static Connected connected(String name) {
        UUID id = UUID.randomUUID();
        AtomicReference<byte[]> sent = new AtomicReference<>();
        AtomicReference<Player> self = new AtomicReference<>();
        ServerInfo lobby = new ServerInfo("lobby", InetSocketAddress.createUnresolved("localhost", 25566));
        ServerConnection connection = (ServerConnection) Proxy.newProxyInstance(
                BridgeCheck.class.getClassLoader(), new Class<?>[] {ServerConnection.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "sendPluginMessage" -> {
                        sent.set((byte[]) arguments[1]);
                        yield true;
                    }
                    case "getPlayer" -> self.get();
                    case "getServerInfo" -> lobby;
                    default -> defaultValue(method.getReturnType());
                });
        Player player = player(name, id, connection);
        self.set(player);
        return new Connected(id, player, connection, sent);
    }

    private static Player player(String name, UUID id, ServerConnection connection) {
        return (Player) Proxy.newProxyInstance(BridgeCheck.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getUsername" -> name;
                    case "getCurrentServer" -> Optional.ofNullable(connection);
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object stub(Class<?> type) {
        return Proxy.newProxyInstance(BridgeCheck.class.getClassLoader(), new Class<?>[] {type},
                (proxy, method, arguments) -> defaultValue(method.getReturnType()));
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type.isPrimitive() && type != void.class) {
            return 0;
        }
        return null;
    }

    private static PluginMessageEvent event(ServerConnection from, byte[] data) {
        ChannelMessageSink sink = (ChannelMessageSink) stub(ChannelMessageSink.class);
        return new PluginMessageEvent(from, sink, CHANNEL, data);
    }

    private static long requestId(byte[] request) throws Exception {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(request))) {
            in.readByte();
            return in.readLong();
        }
    }

    private static void expect(String what, Object actual, Object expected) {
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

    private BridgeCheck() {
    }
}
