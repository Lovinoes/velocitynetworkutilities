import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.velocitynetworkvanish.VanishManager;
import de.lovinoes.velocitynetworkvanish.listener.VanishListener;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** A vanished player must not be findable through a protected command, however it is typed. */
public final class TpaLeakCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        UUID hiddenId = UUID.randomUUID();
        List<Component> told = new CopyOnWriteArrayList<>();
        Player hidden = player("Hidden", hiddenId, Set.of(), new CopyOnWriteArrayList<>());
        Player seeker = player("Seeker", UUID.randomUUID(), Set.of(), told);
        Player staff = player("Staff", UUID.randomUUID(), Set.of("see"), new CopyOnWriteArrayList<>());
        Map<String, Player> byName = Map.of("hidden", hidden);

        ProxyServer proxy = (ProxyServer) Proxy.newProxyInstance(TpaLeakCheck.class.getClassLoader(),
                new Class<?>[] {ProxyServer.class}, (p, method, arguments) -> switch (method.getName()) {
                    case "getPlayer" -> arguments[0] instanceof String name
                            ? Optional.ofNullable(byName.get(name.toLowerCase()))
                            : Optional.empty();
                    default -> null;
                });

        // Only isVanished is used, so nothing the constructor takes matters here.
        VanishManager manager = new VanishManager(null, null, null, null, null, "see", "", "", null, null);
        Field field = VanishManager.class.getDeclaredField("vanishedPlayers");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<UUID> vanished = (Set<UUID>) field.get(manager);
        vanished.add(hiddenId);
        expect("setup: Hidden is vanished", manager.isVanished(hiddenId), true);

        VanishListener listener = new VanishListener(proxy, manager, Set.of("TPA", "/tpahere"), "see",
                "<dark_red>* No player named \"<target>\" was found.</dark_red>");

        for (String command : List.of("tpa Hidden", "TPA hidden", "tpa  Hidden", "tpa Hidden now",
                "huskhomes:tpa Hidden", "minecraft:tpahere   Hidden", " tpa Hidden")) {
            CommandExecuteEvent event = new CommandExecuteEvent(seeker, command);
            listener.onCommandExecute(event);
            expect("\"/" + command + "\" is refused", event.getResult().isAllowed(), false);
        }
        expect("with the language file's message", PlainTextComponentSerializer.plainText().serialize(told.get(0)),
                "* No player named \"Hidden\" was found.");

        CommandExecuteEvent allowed = new CommandExecuteEvent(staff, "tpa Hidden");
        listener.onCommandExecute(allowed);
        expect("staff who can see vanished players are let through", allowed.getResult().isAllowed(), true);

        CommandExecuteEvent other = new CommandExecuteEvent(seeker, "spawn Hidden");
        listener.onCommandExecute(other);
        expect("other commands are untouched", other.getResult().isAllowed(), true);

        CommandExecuteEvent bare = new CommandExecuteEvent(seeker, "tpa");
        listener.onCommandExecute(bare);
        expect("a bare /tpa is untouched", bare.getResult().isAllowed(), true);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static Player player(String name, UUID id, Set<String> permissions, List<Component> told) {
        return (Player) Proxy.newProxyInstance(TpaLeakCheck.class.getClassLoader(), new Class<?>[] {Player.class},
                (p, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getUsername" -> name;
                    case "hasPermission" -> permissions.contains((String) arguments[0]);
                    case "sendMessage" -> {
                        if (arguments != null && arguments.length > 0 && arguments[0] instanceof Component c) {
                            told.add(c);
                        }
                        yield null;
                    }
                    default -> {
                        Class<?> type = method.getReturnType();
                        if (type == boolean.class) {
                            yield false;
                        }
                        yield type.isPrimitive() && type != void.class ? 0 : null;
                    }
                });
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private TpaLeakCheck() {
    }
}
