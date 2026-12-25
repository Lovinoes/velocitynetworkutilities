package de.lovinoes.velocitynetworkvanish;

import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** Vanish updates from another proxy are taken over; echoes and junk change nothing. */
public final class CrossProxyCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        PluginMessagingProvider bus = new PluginMessagingProvider();
        VelocityNetworkAPI api = new VelocityNetworkAPI(null, bus, ServerRules.NONE);
        AtomicInteger snapshots = new AtomicInteger();
        ProxyServer proxy = (ProxyServer) Proxy.newProxyInstance(CrossProxyCheck.class.getClassLoader(),
                new Class<?>[] {ProxyServer.class}, (p, method, arguments) -> switch (method.getName()) {
                    case "getPlayer" -> java.util.Optional.empty();
                    case "getAllServers" -> {
                        snapshots.incrementAndGet();
                        yield List.of();
                    }
                    case "getAllPlayers" -> List.of();
                    default -> null;
                });
        VanishBroadcastChannel channel = new VanishBroadcastChannel(proxy, LoggerFactory.getLogger("t"), "network:vanish");
        VanishManager manager = new VanishManager(proxy, new Object(), null, null, channel, "see", "", "", null, null);
        manager.start();

        UUID player = UUID.randomUUID();
        bus.publish("vanish:update", (player + "|true|Staffer").getBytes(StandardCharsets.UTF_8));
        expect("another proxy's vanish is taken over", manager.isVanished(player), true);
        expect("and shared with the other plugins here", api.isVanished(player), true);
        expect("and sent to this proxy's backends", snapshots.get(), 1);
        expect("with the name, for completion filtering", snapshot(manager), Map.of(player, "Staffer"));

        bus.publish("vanish:update", (player + "|true|Staffer").getBytes(StandardCharsets.UTF_8));
        expect("the same update again (an echo) changes nothing", snapshots.get(), 1);

        bus.publish("vanish:update", (player + "|false|Staffer").getBytes(StandardCharsets.UTF_8));
        expect("an unvanish from another proxy is taken over", manager.isVanished(player), false);
        expect("here too", api.isVanished(player), false);
        expect("and backends are told", snapshots.get(), 2);
        expect("the name is forgotten", snapshot(manager), Map.of());

        bus.publish("vanish:update", "garbage".getBytes(StandardCharsets.UTF_8));
        bus.publish("vanish:update", (player.toString()).getBytes(StandardCharsets.UTF_8));
        expect("junk is ignored", snapshots.get(), 2);

        UUID old = UUID.randomUUID();
        bus.publish("vanish:update", (old + "|true").getBytes(StandardCharsets.UTF_8));
        expect("an update from an older proxy, without a name, still counts", manager.isVanished(old), true);

        manager.stop();
        bus.publish("vanish:update", (UUID.randomUUID() + "|true|X").getBytes(StandardCharsets.UTF_8));
        expect("after stop nothing is heard", snapshots.get(), 3);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, String> snapshot(VanishManager manager) throws Exception {
        Method method = VanishManager.class.getDeclaredMethod("vanishedSnapshot");
        method.setAccessible(true);
        return (Map<UUID, String>) method.invoke(manager);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private CrossProxyCheck() {
    }
}
