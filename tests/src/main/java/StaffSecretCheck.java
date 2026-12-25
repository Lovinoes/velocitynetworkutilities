import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.velocitynetworkchat.ChannelManager;
import de.lovinoes.velocitynetworkchat.ChatChannel;
import de.lovinoes.velocitynetworkchat.command.SwitchChannelCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** Staff chat must be invisible to everyone outside it, and "#" plain text for them. */
public final class StaffSecretCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/config.yml"), dir.resolve("config.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/languages/en-us.yml"), dir.resolve("en.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        YamlConfig config = YamlConfig.load(dir, "config.yml", none);
        YamlConfig language = YamlConfig.load(dir, "en.yml", none);
        ChannelManager channels = new ChannelManager(config, language);

        String staffPermission = "velocitynetworkchat.channel.staff";
        String globalPermission = "velocitynetworkchat.channel.global";
        List<Component> staffTold = new CopyOnWriteArrayList<>();
        List<Component> playerTold = new CopyOnWriteArrayList<>();
        Player staff = player(Set.of(staffPermission, globalPermission), staffTold);
        Player player = player(Set.of(globalPermission), playerTold);

        expect("staff: #hello goes to staff chat", route(channels, staff, "#hello"), Optional.of("STAFF"));
        expect("player: #hello is not a trigger at all", route(channels, player, "#hello"), Optional.empty());
        expect("staff: a lone # is ordinary text", route(channels, staff, "#"), Optional.empty());
        expect("staff: # followed by spaces is ordinary text", route(channels, staff, "#   "), Optional.empty());
        expect("player: !hello still goes to global", route(channels, player, "!hello"), Optional.of("GLOBAL"));
        Player noGlobal = player(Set.of(), new CopyOnWriteArrayList<>());
        expect("without global permission, ! is ordinary text too", route(channels, noGlobal, "!hello"),
                Optional.empty());

        SwitchChannelCommand command = new SwitchChannelCommand(channels, language);
        command.execute(invocation(player, "staff"));
        command.execute(invocation(player, "doesnotexist"));
        String staffReply = plain(playerTold.get(0));
        String unknownReply = plain(playerTold.get(1));
        expect("/ch staff answers like a channel that does not exist", staffReply,
                unknownReply.replace("doesnotexist", "staff"));
        expect("and never mentions permission", staffReply.toLowerCase().contains("permission")
                || staffReply.toLowerCase().contains("may not"), false);
        expect("the player's channel did not change", channels.activeChannel(uuid(player)).key(), "GLOBAL");

        command.execute(invocation(staff, "staff"));
        expect("staff can still switch", channels.activeChannel(uuid(staff)).key(), "STAFF");
        expect("and is told so", plain(staffTold.get(0)), "* You are now talking in Staff.");

        List<String> playerSuggestions = command.suggestAsync(invocation(player, "")).get();
        List<String> staffSuggestions = command.suggestAsync(invocation(staff, "")).get();
        expect("tab completion hides staff from players", playerSuggestions.contains("STAFF"), false);
        expect("and shows it to staff", staffSuggestions.contains("STAFF"), true);

        command.execute(invocation(player));
        expect("the usage comes from the language file", plain(playerTold.get(2)), "» /ch [channel]");

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static Optional<String> route(ChannelManager channels, Player sender, String message) {
        return channels.byPrefixTrigger(message,
                channel -> channel.permission().isEmpty() || sender.hasPermission(channel.permission()))
                .map(ChatChannel::key);
    }

    private static UUID uuid(Player player) {
        return player.getUniqueId();
    }

    private static Player player(Set<String> permissions, List<Component> told) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(StaffSecretCheck.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getUsername" -> "Tester";
                    case "hasPermission" -> permissions.contains((String) arguments[0]);
                    case "sendMessage" -> {
                        if (arguments != null && arguments.length > 0 && arguments[0] instanceof Component c) {
                            told.add(c);
                        }
                        yield null;
                    }
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == arguments[0];
                    default -> {
                        Class<?> type = method.getReturnType();
                        if (type == boolean.class) {
                            yield false;
                        }
                        yield type.isPrimitive() && type != void.class ? 0 : null;
                    }
                });
    }

    private static SimpleCommand.Invocation invocation(Player source, String... arguments) {
        return (SimpleCommand.Invocation) Proxy.newProxyInstance(StaffSecretCheck.class.getClassLoader(),
                new Class<?>[] {SimpleCommand.Invocation.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "source" -> source;
                    case "arguments" -> arguments;
                    case "alias" -> "ch";
                    default -> null;
                });
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private StaffSecretCheck() {
    }
}
