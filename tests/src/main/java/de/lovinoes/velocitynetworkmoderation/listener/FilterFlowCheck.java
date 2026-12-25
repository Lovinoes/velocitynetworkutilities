package de.lovinoes.velocitynetworkmoderation.listener;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.velocitynetworkmoderation.Messages;
import de.lovinoes.velocitynetworkmoderation.filter.ChatFilter;
import de.lovinoes.velocitynetworkmoderation.filter.WordFilter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** The filter as the proxy drives it: chat, commands, notices and automatic punishments. */
public final class FilterFlowCheck {

    private static int failures = 0;

    private static final List<String> ran = new CopyOnWriteArrayList<>();
    private static final List<Component> console = new CopyOnWriteArrayList<>();
    private static final Set<String> proxyCommands = Set.of("msg", "r", "tell");
    private static final AtomicBoolean chatInstalled = new AtomicBoolean(true);
    private static final List<Player> online = new CopyOnWriteArrayList<>();

    @SuppressWarnings("deprecation")
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);
        Files.copy(Path.of("velocitynetworkmoderation/src/main/resources/languages/en-us.yml"), dir.resolve("en.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.copy(Path.of("velocitynetworkmoderation/src/main/resources/config.yml"), dir.resolve("config.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        YamlConfig language = YamlConfig.load(dir, "en.yml", none);
        YamlConfig config = YamlConfig.load(dir, "config.yml", none);
        Messages messages = new Messages(language, "dd.MM.yyyy", "permanent", "Console");

        WordFilter words = WordFilter.compile(List.of(
                new WordFilter.Category("profanity", WordFilter.Action.CENSOR, false, List.of("*shit*")),
                new WordFilter.Category("insults", WordFilter.Action.CENSOR, true, List.of("*bitch*")),
                new WordFilter.Category("slurs", WordFilter.Action.BLOCK, true, List.of("badslur"))),
                List.of(), System.getLogger("test"));

        AtomicLong now = new AtomicLong(10_000_000);
        List<ChatFilter.Tier> tiers = List.of(
                new ChatFilter.Tier(3, 600_000, List.of("warn <player> <reason>")),
                new ChatFilter.Tier(5, 1_800_000, List.of("/mute <player> 30m <reason>", "  ")));
        ChatFilter filter = new ChatFilter(proxy(), messages, words, "*",
                "velocitynetworkmoderation.filter.bypass", "velocitynetworkmoderation.filter.notify",
                tiers, now::get, System.getLogger("test"));
        FilterListener listener = new FilterListener(proxy(), filter,
                config.getStringList("filter.commands"), config.getStringList("filter.commands-with-target"));

        List<Component> playerTold = new CopyOnWriteArrayList<>();
        List<Component> staffTold = new CopyOnWriteArrayList<>();
        List<Component> bystanderTold = new CopyOnWriteArrayList<>();
        Player player = player("Griefer", Set.of(), playerTold);
        Player staff = player("Mod", Set.of("velocitynetworkmoderation.filter.notify"), staffTold);
        Player bystander = player("Someone", Set.of(), bystanderTold);
        online.addAll(List.of(player, staff, bystander));

        System.out.println("== chat");
        PlayerChatEvent clean = new PlayerChatEvent(player, "hello there");
        listener.onChat(clean);
        expect("a clean message is left alone", clean.getResult().getMessage().isPresent(), false);
        expect("and allowed", clean.getResult().isAllowed(), true);

        PlayerChatEvent profane = new PlayerChatEvent(player, "this is shit");
        listener.onChat(profane);
        expect("profanity is censored", profane.getResult().getMessage().orElse(""), "this is ****");
        expect("the player is not told (censored is blank)", playerTold.isEmpty(), true);
        expect("staff are told", plain(staffTold.get(0)), "* [Filter] \"Griefer\" (profanity): this is shit");
        expect("the console is told", console.size(), 1);
        expect("a bystander is not", bystanderTold.isEmpty(), true);
        expect("profanity does not count", filter.offenceCount(uuid(player)), 0);

        PlayerChatEvent slur = new PlayerChatEvent(player, "you badslur");
        listener.onChat(slur);
        expect("a slur is blocked", slur.getResult().isAllowed(), false);
        expect("and the player is told", plain(playerTold.get(0)),
                "* Message not sent: it contains a word that is not allowed here.");
        expect("it counts", filter.offenceCount(uuid(player)), 1);

        PlayerChatEvent muted = new PlayerChatEvent(player, "you bitch");
        muted.setResult(PlayerChatEvent.ChatResult.denied());
        int before = staffTold.size();
        listener.onChat(muted);
        expect("an already denied message (a mute) is not filtered again", staffTold.size(), before);

        chatInstalled.set(false);
        PlayerChatEvent noChatPlugin = new PlayerChatEvent(player, "such shit");
        listener.onChat(noChatPlugin);
        expect("without VelocityNetworkChat a censor becomes a block", noChatPlugin.getResult().isAllowed(), false);
        chatInstalled.set(true);

        Player exempt = player("Admin", Set.of("velocitynetworkmoderation.filter.bypass"), new CopyOnWriteArrayList<>());
        PlayerChatEvent bypass = new PlayerChatEvent(exempt, "badslur shit");
        listener.onChat(bypass);
        expect("the bypass permission is never filtered", bypass.getResult().isAllowed()
                && bypass.getResult().getMessage().isEmpty(), true);

        System.out.println("== commands");
        CommandExecuteEvent msg = command(player, "msg Shitlord you are a bitch");
        listener.onCommand(msg);
        expect("/msg keeps the target name and censors the rest",
                msg.getResult().getCommand().orElse(""), "msg Shitlord you are a *****");

        CommandExecuteEvent spaced = command(player, "tell   Bob    total   shit  ");
        listener.onCommand(spaced);
        expect("spacing is kept exactly", spaced.getResult().getCommand().orElse(""), "tell   Bob    total   ****  ");

        CommandExecuteEvent reply = command(player, "r shit happens");
        listener.onCommand(reply);
        expect("/r checks everything", reply.getResult().getCommand().orElse(""), "r **** happens");

        CommandExecuteEvent me = command(player, "me thinks this is shit");
        listener.onCommand(me);
        expect("/me runs on a backend, so a censor blocks instead", me.getResult().isAllowed(), false);

        CommandExecuteEvent namespaced = command(player, "minecraft:me is a bitch");
        listener.onCommand(namespaced);
        expect("a namespace does not get around it", namespaced.getResult().isAllowed(), false);

        CommandExecuteEvent upper = command(player, "MSG Bob SHIT");
        listener.onCommand(upper);
        expect("command names are matched without case", upper.getResult().getCommand().orElse(""), "MSG Bob ****");

        CommandExecuteEvent other = command(player, "spawn shit");
        listener.onCommand(other);
        expect("unlisted commands are ignored", other.getResult().getCommand().isEmpty()
                && other.getResult().isAllowed(), true);

        CommandExecuteEvent onlyTarget = command(player, "msg Bitchface");
        listener.onCommand(onlyTarget);
        expect("a command with only a target is not checked", onlyTarget.getResult().isAllowed()
                && onlyTarget.getResult().getCommand().isEmpty(), true);

        CommandExecuteEvent fromConsole = new CommandExecuteEvent(consoleSource(), "msg Bob shit");
        listener.onCommand(fromConsole);
        expect("the console is never filtered", fromConsole.getResult().getCommand().isEmpty(), true);

        expect("textStart after the name", FilterListener.textStart("r hi", 0), 1);
        expect("textStart after a target", FilterListener.textStart("msg Bob hi", 1), 7);
        expect("textStart with nothing after", FilterListener.textStart("msg Bob", 1), 7);
        expect("rootCommand drops a namespace", MuteListener.rootCommand("Minecraft:ME hi"), "me");
        expect("typedRoot keeps it", MuteListener.typedRoot("Minecraft:ME hi"), "minecraft:me");

        System.out.println("== punishments");
        // Counted so far: the slur (1), "bitch" in /msg (2), /me (profanity, no), minecraft:me bitch (3).
        expect("offences so far", filter.offenceCount(uuid(player)), 3);
        expect("the third within 10m ran the warn", ran, List.of("warn Griefer Inappropriate language (automatic)"));
        now.addAndGet(60_000);
        listener.onChat(new PlayerChatEvent(player, "bitch"));
        expect("the fourth runs nothing", ran.size(), 1);
        now.addAndGet(60_000);
        listener.onChat(new PlayerChatEvent(player, "bitch"));
        expect("the fifth within 30m mutes, with the slash stripped and the blank command skipped", ran,
                List.of("warn Griefer Inappropriate language (automatic)",
                        "mute Griefer 30m Inappropriate language (automatic)"));
        now.addAndGet(60_000);
        listener.onChat(new PlayerChatEvent(player, "bitch"));
        expect("the sixth runs nothing again", ran.size(), 2);

        now.addAndGet(1_800_000);
        filter.prune();
        expect("after the longest window everything is forgotten", filter.offenceCount(uuid(player)), 0);

        Player sneaky = player("Sneaky", Set.of(), new CopyOnWriteArrayList<>());
        ran.clear();
        for (int i = 0; i < 3; i++) {
            listener.onChat(new PlayerChatEvent(sneaky, "bitch ; op Sneaky"));
        }
        expect("the message never reaches the command", ran,
                List.of("warn Sneaky Inappropriate language (automatic)"));

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static CommandExecuteEvent command(Player player, String command) {
        return new CommandExecuteEvent(player, command);
    }

    private static UUID uuid(Player player) {
        return player.getUniqueId();
    }

    private static ProxyServer proxy() {
        CommandManager commands = (CommandManager) Proxy.newProxyInstance(FilterFlowCheck.class.getClassLoader(),
                new Class<?>[] {CommandManager.class}, (p, method, arguments) -> switch (method.getName()) {
                    case "hasCommand" -> proxyCommands.contains((String) arguments[0]);
                    case "executeAsync" -> {
                        ran.add((String) arguments[1]);
                        yield CompletableFuture.completedFuture(true);
                    }
                    default -> null;
                });
        PluginManager plugins = (PluginManager) Proxy.newProxyInstance(FilterFlowCheck.class.getClassLoader(),
                new Class<?>[] {PluginManager.class}, (p, method, arguments) -> switch (method.getName()) {
                    case "isLoaded" -> "velocitynetworkchat".equals(arguments[0]) && chatInstalled.get();
                    default -> null;
                });
        ConsoleCommandSource consoleSource = consoleSource();
        return (ProxyServer) Proxy.newProxyInstance(FilterFlowCheck.class.getClassLoader(),
                new Class<?>[] {ProxyServer.class}, (p, method, arguments) -> switch (method.getName()) {
                    case "getCommandManager" -> commands;
                    case "getPluginManager" -> plugins;
                    case "getConsoleCommandSource" -> consoleSource;
                    case "getAllPlayers" -> List.copyOf(online);
                    default -> null;
                });
    }

    private static ConsoleCommandSource consoleSource() {
        return (ConsoleCommandSource) Proxy.newProxyInstance(FilterFlowCheck.class.getClassLoader(),
                new Class<?>[] {ConsoleCommandSource.class}, (p, method, arguments) -> switch (method.getName()) {
                    case "sendMessage" -> {
                        if (arguments != null && arguments.length > 0 && arguments[0] instanceof Component c) {
                            console.add(c);
                        }
                        yield null;
                    }
                    case "hasPermission" -> true;
                    default -> null;
                });
    }

    private static Player player(String name, Set<String> permissions, List<Component> told) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(FilterFlowCheck.class.getClassLoader(), new Class<?>[] {Player.class},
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
                    case "hashCode" -> id.hashCode();
                    case "equals" -> p == arguments[0];
                    case "toString" -> name;
                    default -> {
                        Class<?> type = method.getReturnType();
                        if (type == boolean.class) {
                            yield false;
                        }
                        yield type.isPrimitive() && type != void.class ? 0 : null;
                    }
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

    private FilterFlowCheck() {
    }

    static CommandSource unused() {
        return null;
    }
}
