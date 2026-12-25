import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.proxy.server.ServerPing.SamplePlayer;
import de.lovinoes.velocitynetworkvanish.VanishManager;
import de.lovinoes.velocitynetworkvanish.listener.VanishListener;
import net.kyori.adventure.text.Component;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The server list: neither the count nor the hover may give a vanished player away. */
public final class PingCheck {

    private static final Fakes FAKES = new Fakes();
    private static final VanishManager MANAGER =
            new VanishManager(FAKES.proxy, null, null, null, null, "see", "", "", null, null);
    private static final VanishListener LISTENER = new VanishListener(FAKES.proxy, MANAGER, Set.of(), "see", "");

    public static void main(String[] args) throws Exception {
        Fakes.Connection al = FAKES.join("Al", "1.1.1.1");
        FAKES.join("Alice", "1.1.1.2");
        FAKES.join("Bob_2", "1.1.1.3");

        // The way Velocity-CTD fills it by default: a line of text, then one name per line.
        ServerPing shown = ping(3, "§7Players online: §f3§7/§f100", "Al", "Alice", "Bob_2");
        Fakes.expect("nobody vanished: untouched", names(answer(shown)),
                List.of("§7Players online: §f3§7/§f100", "Al", "Alice", "Bob_2"));

        vanish(al.id);
        ServerPing answer = answer(shown);
        Fakes.expect("the count leaves the vanished player out", answer.getPlayers().orElseThrow().getOnline(), 2);
        Fakes.expect("the maximum stays", answer.getPlayers().orElseThrow().getMax(), 100);
        Fakes.expect("their line is gone, a longer name with theirs in it is not", names(answer),
                List.of("§7Players online: §f3§7/§f100", "Alice", "Bob_2"));
        Fakes.expect("description and version are kept", Fakes.plain(answer.getDescriptionComponent())
                + answer.getVersion().getName(), "motdtest");
        Fakes.expect("coloured, in other capitals, and among others", names(answer(ping(3, "§aAl", "§#a1b2c3AL",
                "&cAl", "Bob_2, Al, Alice", "Bob_2, Alice"))), List.of("Bob_2, Alice"));

        FAKES.online.keySet().forEach(PingCheck::vanish);
        Fakes.expect("everyone vanished: an empty server", answer(shown).getPlayers().orElseThrow().getOnline(), 0);
        Fakes.expect("never below zero", answer(ping(1)).getPlayers().orElseThrow().getOnline(), 0);

        ServerPing hidden = ping(3).asBuilder().nullPlayers().build();
        Fakes.expect("a ping that hides its players keeps hiding them", answer(hidden).getPlayers().isEmpty(), true);
        Fakes.finish();
    }

    @SuppressWarnings("unchecked")
    private static void vanish(UUID id) {
        try {
            Field field = VanishManager.class.getDeclaredField("vanishedPlayers");
            field.setAccessible(true);
            ((Set<UUID>) field.get(MANAGER)).add(id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ServerPing answer(ServerPing ping) {
        InboundConnection connection = (InboundConnection) Proxy.newProxyInstance(PingCheck.class.getClassLoader(),
                new Class<?>[] {InboundConnection.class}, (proxy, method, arguments) -> null);
        ProxyPingEvent event = new ProxyPingEvent(connection, ping);
        LISTENER.onPing(event);
        return event.getPing();
    }

    private static ServerPing ping(int online, String... lines) {
        return ServerPing.builder().version(new ServerPing.Version(1, "test")).description(Component.text("motd"))
                .onlinePlayers(online).maximumPlayers(100)
                .samplePlayers(java.util.Arrays.stream(lines)
                        .map(line -> new SamplePlayer(line, UUID.randomUUID())).toList())
                .build();
    }

    private static List<String> names(ServerPing ping) {
        return ping.getPlayers().orElseThrow().getSample().stream().map(SamplePlayer::getName).toList();
    }

    private PingCheck() {
    }
}
