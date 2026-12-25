import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** A proxy with players on it, as far as the listeners and commands under test look. */
final class Fakes {

    static int failures = 0;

    /** Who the proxy says is online, by UUID. Tests put connections in and take them out. */
    final Map<UUID, Player> online = new ConcurrentHashMap<>();
    final List<Component> console = new CopyOnWriteArrayList<>();
    final ProxyServer proxy;

    Fakes() {
        ConsoleCommandSource consoleSource = (ConsoleCommandSource) Proxy.newProxyInstance(
                Fakes.class.getClassLoader(), new Class<?>[] {ConsoleCommandSource.class},
                (p, method, arguments) -> {
                    if (method.getName().equals("sendMessage") && arguments != null
                            && arguments[0] instanceof Component c) {
                        console.add(c);
                    }
                    return method.getReturnType() == boolean.class ? true : null;
                });
        proxy = (ProxyServer) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {ProxyServer.class},
                (p, method, arguments) -> switch (method.getName()) {
                    case "getConsoleCommandSource" -> consoleSource;
                    case "getAllPlayers" -> List.copyOf(online.values());
                    case "getPlayer" -> arguments[0] instanceof UUID id
                            ? Optional.ofNullable(online.get(id))
                            : online.values().stream()
                                    .filter(player -> player.getUsername().equalsIgnoreCase((String) arguments[0]))
                                    .findFirst();
                    default -> null;
                });
    }

    /** One connection. Two with the same id are two connections of the same account. */
    static final class Connection {
        final UUID id;
        final String name;
        final Set<String> permissions;
        final String address;
        final List<Component> told = new CopyOnWriteArrayList<>();
        final List<Component> disconnectedWith = new CopyOnWriteArrayList<>();
        final Player player;

        Connection(UUID id, String name, String address, Set<String> permissions) {
            this.id = id;
            this.name = name;
            this.address = address;
            this.permissions = permissions;
            this.player = (Player) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {Player.class},
                    (p, method, arguments) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getUsername" -> name;
                        case "hasPermission" -> permissions.contains((String) arguments[0]);
                        case "getRemoteAddress" -> InetSocketAddress.createUnresolved(address, 25565);
                        case "getCurrentServer" -> Optional.empty();
                        case "sendMessage" -> {
                            if (arguments != null && arguments.length > 0 && arguments[0] instanceof Component c) {
                                told.add(c);
                            }
                            yield null;
                        }
                        case "disconnect" -> {
                            disconnectedWith.add((Component) arguments[0]);
                            yield null;
                        }
                        case "equals" -> p == arguments[0];
                        case "hashCode" -> System.identityHashCode(p);
                        case "toString" -> "Player[" + name + "]";
                        default -> {
                            Class<?> type = method.getReturnType();
                            if (type == boolean.class) {
                                yield false;
                            }
                            yield type.isPrimitive() && type != void.class ? 0 : null;
                        }
                    });
        }

        List<String> toldPlain() {
            List<String> lines = new ArrayList<>();
            told.forEach(component -> lines.add(plain(component)));
            return lines;
        }
    }

    Connection join(String name, String address, String... permissions) {
        Connection connection = new Connection(UUID.randomUUID(), name, address, Set.of(permissions));
        online.put(connection.id, connection.player);
        return connection;
    }

    /** A second connection of the same account, which the proxy does not register. */
    static Connection duplicateOf(Connection original) {
        return new Connection(original.id, original.name, original.address, original.permissions);
    }

    static SimpleCommand.Invocation invocation(CommandSource source, String alias, String... arguments) {
        return (SimpleCommand.Invocation) Proxy.newProxyInstance(Fakes.class.getClassLoader(),
                new Class<?>[] {SimpleCommand.Invocation.class}, (p, method, args) -> switch (method.getName()) {
                    case "source" -> source;
                    case "arguments" -> arguments;
                    case "alias" -> alias;
                    default -> null;
                });
    }

    static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
    }

    static void expect(String what, Object actual, Object wanted) {
        if (!Objects.equals(actual, wanted)) {
            failures++;
            System.out.println(" FAIL " + what + ": got " + actual + ", wanted " + wanted);
        } else {
            System.out.println("   ok " + what);
        }
    }

    static void finish() {
        int failed = failures;
        failures = 0;
        System.out.println(failed == 0 ? "\nALL OK" : "\n" + failed + " FAILED");
        if (failed > 0) {
            throw new AssertionError(failed + " failed");
        }
    }
}
