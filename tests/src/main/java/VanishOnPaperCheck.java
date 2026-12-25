import com.destroystokyo.paper.event.brigadier.AsyncPlayerSendSuggestionsEvent;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import de.lovinoes.papernetworkvanish.VanishStateListener;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/** What a backend does with the vanish state: tag, hide, and keep names out of suggestions. */
public final class VanishOnPaperCheck {

    private static final Map<UUID, Player> ONLINE = new HashMap<>();
    /** Everything done to players, in order. */
    private static final List<String> DONE = new ArrayList<>();
    private static final Set<UUID> TAGGED = new java.util.HashSet<>();

    public static void main(String[] args) throws Exception {
        BukkitScheduler scheduler = fake(BukkitScheduler.class, (method, arguments) -> {
            if (method.equals("runTask") && arguments[1] instanceof Runnable task) {
                task.run();
            }
            return null;
        });
        // Straight into the field: setServer wants a real server's build information.
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, fake(Server.class, (method, arguments) -> switch (method) {
            case "getLogger" -> Logger.getLogger("test");
            case "getPlayer" -> ONLINE.get((UUID) arguments[0]);
            case "getOnlinePlayers" -> List.copyOf(ONLINE.values());
            case "getScheduler" -> scheduler;
            case "getPluginManager" -> fake(org.bukkit.plugin.PluginManager.class, (m, a) -> null);
            case "getName", "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "test";
            default -> null;
        }));
        Plugin plugin = fake(Plugin.class, (method, arguments) -> method.equals("getLogger") ? Logger.getLogger("test") : null);
        VanishStateListener listener = new VanishStateListener(plugin, "see");

        Player steve = player("Steve");
        Player alex = player("Alex");
        Player staff = player("Staff", "see");

        listener.onPluginMessageReceived("network:vanish", alex, snapshot(steve, "Steve"));
        Fakes.expect("tagged before anyone is hidden, and hidden only from who may not see", DONE,
                List.of("tag Steve", "Alex can no longer see Steve"));

        DONE.clear();
        listener.onPluginMessageReceived("network:vanish", alex, snapshot());
        Fakes.expect("untagged and shown again", DONE.get(0), "untag Steve");
        Fakes.expect("to everyone", DONE.contains("Alex can see Steve") && DONE.contains("Staff can see Steve"), true);

        // Vanished, leaves, is unvanished while away, comes back: the server still has the tag.
        listener.onPluginMessageReceived("network:vanish", alex, snapshot(steve, "Steve"));
        ONLINE.remove(steve.getUniqueId());
        listener.onPluginMessageReceived("network:vanish", alex, snapshot());
        Fakes.expect("away: the tag is still there", TAGGED.contains(steve.getUniqueId()), true);
        ONLINE.put(steve.getUniqueId(), steve);
        PlayerJoinEvent join = new PlayerJoinEvent(steve, Component.empty());
        listener.onJoinTag(join);
        listener.onPlayerJoin(join);
        Fakes.expect("gone once they are back", TAGGED.contains(steve.getUniqueId()), false);

        listener.onPluginMessageReceived("network:vanish", alex, snapshot(steve, "Steve"));
        ONLINE.remove(steve.getUniqueId());
        TAGGED.clear();
        ONLINE.put(steve.getUniqueId(), steve);
        listener.onJoinTag(join);
        Fakes.expect("still vanished: tagged the moment they join", TAGGED.contains(steve.getUniqueId()), true);

        Fakes.expect("the name is gone from suggestions, in any capitals", suggest(listener, alex, "Alex", "steve", "Steven"),
                List.of("Alex", "Steven"));
        Fakes.expect("only the name: nothing left", suggest(listener, alex, "Steve"), List.of());
        Fakes.expect("staff still get it", suggest(listener, staff, "Alex", "Steve"), List.of("Alex", "Steve"));
        listener.onPluginMessageReceived("network:vanish", alex, snapshot());
        Fakes.expect("nobody vanished: untouched", suggest(listener, alex, "Alex", "Steve"), List.of("Alex", "Steve"));
        Fakes.finish();
    }

    private static List<String> suggest(VanishStateListener listener, Player player, String... names) {
        StringRange range = StringRange.between(5, 6);
        AsyncPlayerSendSuggestionsEvent event = new AsyncPlayerSendSuggestionsEvent(player,
                new Suggestions(range, java.util.Arrays.stream(names).map(name -> new Suggestion(range, name)).toList()),
                "/tpa S");
        listener.onSuggestions(event);
        return event.getSuggestions().getList().stream().map(Suggestion::getText).toList();
    }

    private static byte[] snapshot(Object... players) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeInt(players.length / 2);
            for (int i = 0; i < players.length; i += 2) {
                out.writeUTF(((Player) players[i]).getUniqueId().toString());
                out.writeUTF((String) players[i + 1]);
            }
        }
        return buffer.toByteArray();
    }

    private static Player player(String name, String... permissions) {
        UUID id = UUID.randomUUID();
        Player player = fake(Player.class, (method, arguments) -> switch (method) {
            case "getUniqueId" -> id;
            case "getName", "toString" -> name;
            case "hasPermission" -> Set.of(permissions).contains(String.valueOf(arguments[0]));
            case "setMetadata" -> TAGGED.add(id) | DONE.add("tag " + name) ? null : null;
            case "removeMetadata" -> TAGGED.remove(id) | DONE.add("untag " + name) ? null : null;
            case "hidePlayer" -> DONE.add(name + " can no longer see " + arguments[1]) ? null : null;
            case "showPlayer" -> DONE.add(name + " can see " + arguments[1]) ? null : null;
            default -> null;
        });
        ONLINE.put(id, player);
        return player;
    }

    private interface Answer {
        Object to(String method, Object[] arguments);
    }

    private static <T> T fake(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(VanishOnPaperCheck.class.getClassLoader(), new Class<?>[] {type},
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

    private VanishOnPaperCheck() {
    }
}
