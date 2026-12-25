import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Server;

import java.lang.reflect.Field;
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
    /** Servers in velocity.toml, installed plugins, and commands the proxy itself has. */
    final Set<String> servers = ConcurrentHashMap.newKeySet();
    final Set<String> plugins = ConcurrentHashMap.newKeySet();
    final Set<String> commands = ConcurrentHashMap.newKeySet();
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
        PluginManager pluginManager = (PluginManager) Proxy.newProxyInstance(Fakes.class.getClassLoader(),
                new Class<?>[] {PluginManager.class}, (p, method, arguments) ->
                        method.getName().equals("isLoaded") ? plugins.contains((String) arguments[0]) : null);
        CommandManager commandManager = (CommandManager) Proxy.newProxyInstance(Fakes.class.getClassLoader(),
                new Class<?>[] {CommandManager.class}, (p, method, arguments) ->
                        method.getName().equals("hasCommand") ? commands.contains((String) arguments[0]) : null);
        proxy = (ProxyServer) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {ProxyServer.class},
                (p, method, arguments) -> switch (method.getName()) {
                    case "getConsoleCommandSource" -> consoleSource;
                    case "getAllPlayers" -> List.copyOf(online.values());
                    case "getPluginManager" -> pluginManager;
                    case "getCommandManager" -> commandManager;
                    case "getServer" -> servers.contains((String) arguments[0])
                            ? Optional.of(Proxy.newProxyInstance(Fakes.class.getClassLoader(),
                                    new Class<?>[] {RegisteredServer.class}, (s, m, a) -> null))
                            : Optional.empty();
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
        /** Plugin messages to the backend through this player. */
        final List<byte[]> sent = new CopyOnWriteArrayList<>();
        final Player player;
        /** The backend they are on, or null while on none. */
        volatile String server;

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
                        case "getCurrentServer" -> Optional.ofNullable(connection());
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

        /** This player's connection to the backend they are on now. */
        ServerConnection connection() {
            String backend = server;
            return backend == null ? null : (ServerConnection) Proxy.newProxyInstance(Fakes.class.getClassLoader(),
                    new Class<?>[] {ServerConnection.class}, (p, method, arguments) -> switch (method.getName()) {
                        case "getServerInfo" -> new ServerInfo(backend, InetSocketAddress.createUnresolved("backend", 25565));
                        case "getPlayer" -> player;
                        case "sendPluginMessage" -> sent.add((byte[]) arguments[1]);
                        default -> null;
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

    /** Joins and lands on this backend. */
    Connection joinOn(String server, String name, String... permissions) {
        Connection connection = join(name, "1.1.1.1", permissions);
        connection.server = server;
        return connection;
    }

    /** A second connection of the same account, which the proxy does not register. */
    static Connection duplicateOf(Connection original) {
        return new Connection(original.id, original.name, original.address, original.permissions);
    }

    /** What a fake does when called. Null stands for nothing, false or 0. */
    interface Answer {
        Object to(String method, Object[] arguments);
    }

    static <T> T fake(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {type},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("equals")) {
                        return proxy == arguments[0];
                    }
                    if (method.getName().equals("hashCode")) {
                        return System.identityHashCode(proxy);
                    }
                    Object result = answer.to(method.getName(), arguments);
                    Class<?> returned = method.getReturnType();
                    if (result == null && returned == boolean.class) {
                        return false;
                    }
                    return result == null && returned.isPrimitive() && returned != void.class ? 0 : result;
                }));
    }

    /** Makes this the running Paper server. Straight into the field: setServer wants a real one's build information. */
    static void bukkit(Server server) throws ReflectiveOperationException {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);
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
