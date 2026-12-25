import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import checks.TestDatabase;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.velocitynetworkchat.AntiSpam;
import de.lovinoes.velocitynetworkchat.ChannelManager;
import de.lovinoes.velocitynetworkchat.MentionService;
import de.lovinoes.velocitynetworkchat.PlaceholderResolver;
import de.lovinoes.velocitynetworkchat.PlayerActions;
import de.lovinoes.velocitynetworkchat.Ranks;
import de.lovinoes.velocitynetworkchat.SenderQueue;
import de.lovinoes.velocitynetworkchat.listener.ChatListener;
import de.lovinoes.velocitynetworkchat.showcase.ShowcaseService;
import de.lovinoes.velocitynetworkmoderation.Messages;
import de.lovinoes.velocitynetworkmoderation.filter.ChatFilter;
import de.lovinoes.velocitynetworkmoderation.filter.WordFilter;
import de.lovinoes.velocitynetworkmoderation.listener.FilterListener;
import de.lovinoes.velocitynetworkmoderation.listener.MuteListener;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentManager;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;
import de.lovinoes.velocitynetworkplayerinfo.listener.JoinLeaveListener;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.ServerRules.Feature;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;
import de.lovinoes.velocitynetworkutilities.util.BackendCommands;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Switching things off per server. Chat and commands go through every listener in the order the
 * proxy calls them, since what one decides changes what the next may do.
 */
public final class ServerRulesCheck {

    private static final String STAFF = "velocitynetworkchat.channel.staff";
    private static final String GLOBAL = "velocitynetworkchat.channel.global";
    private static final Logger LOG = LoggerFactory.getLogger("test");

    // New in main, since this runs once per database and nobody from the last round may be left.
    private static Fakes fakes;
    private static MuteListener mute;
    private static FilterListener filter;
    private static ChatListener chat;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        fakes = new Fakes();
        fakes.servers.addAll(Set.of("lobby", "minigames", "quiet"));
        fakes.plugins.add("velocitynetworkchat");
        fakes.commands.addAll(Set.of("g", "m", "msg"));

        ServerRules rules = reading(dir);
        try (DatabaseManager database = TestDatabase.open(dir)) {
            new VelocityNetworkAPI(database, new PluginMessagingProvider(), rules);
            PunishmentManager punishments = listeners(dir, database);
            chat();
            commands(punishments);
        }
        joinMessages();
        Fakes.finish();
    }

    private static ServerRules reading(Path dir) throws Exception {
        System.out.println("== reading the config");
        List<String> warnings = new ArrayList<>();
        Logger logger = (Logger) Proxy.newProxyInstance(ServerRulesCheck.class.getClassLoader(),
                new Class<?>[] {Logger.class}, (proxy, method, arguments) -> {
                    warnings.add(String.valueOf(arguments[0]));
                    return null;
                });
        ServerRules rules = ServerRules.read(yaml(dir, """
                servers:
                  minigames:
                    disable: [chat, showcase, Join-Messages]
                    backend-commands: [G, "/m"]
                  "bedwars-*":
                    disable: showcase
                  "*":
                    disable: [vote-messages]
                  quiet:
                    disable: [anti-spam, filter]
                  typo:
                    disable: [chta]
                  broken: chat
                  empty:
                """), fakes.proxy, logger);
        Fakes.expect("a warning each for the unknown server, the unknown word and the two that say nothing",
                warnings.size(), 4);

        Fakes.Connection player = fakes.joinOn("minigames", "Reader");
        Fakes.expect("listed: off", rules.isOff(player.player, Feature.CHAT), true);
        Fakes.expect("in any capitals", rules.isOff(player.player, Feature.JOIN_MESSAGES), true);
        Fakes.expect("not listed: on", rules.isOff(player.player, Feature.FILTER), false);
        Fakes.expect("the rule for every server counts as well", rules.isOff(player.player, Feature.VOTE_MESSAGES), true);
        Fakes.expect("a command, however written", rules.isBackendCommand(player.player, "g")
                && rules.isBackendCommand(player.player, "m"), true);
        player.server = "Bedwars-12";
        Fakes.expect("a wildcard, and a single word instead of a list", rules.isOff(player.player, Feature.SHOWCASE), true);
        Fakes.expect("only what it says", rules.isOff(player.player, Feature.CHAT), false);
        player.server = "bedwars";
        Fakes.expect("the wildcard needs the rest of the name", rules.isOff(player.player, Feature.SHOWCASE), false);
        player.server = null;
        Fakes.expect("between two servers nothing is off", rules.isOff(player.player, Feature.VOTE_MESSAGES), false);
        Fakes.expect("the shipped config switches nothing off", ServerRules.read(YamlConfig.load(dir, "shipped.yml",
                "config.yml", new URLClassLoader(new URL[] {Path.of("velocitynetworkutilities/src/main/resources")
                        .toUri().toURL()}, null)), fakes.proxy, logger).isOff(player.player, Feature.CHAT), false);
        fakes.online.clear();
        return rules;
    }

    private static void chat() throws Exception {
        System.out.println("== chat");
        Fakes.Connection gamer = fakes.joinOn("minigames", "Gamer", GLOBAL);
        Fakes.Connection staff = fakes.joinOn("minigames", "Staff", GLOBAL, STAFF);
        Fakes.Connection visitor = fakes.joinOn("lobby", "Visitor", GLOBAL);
        Fakes.Connection admin = fakes.joinOn("lobby", "Admin", GLOBAL, STAFF, "velocitynetworkvanish.see");

        PlayerChatEvent own = say(gamer, "gg everyone");
        Fakes.expect("chat off: the message goes on to the server, unchanged",
                own.getResult().isAllowed() && own.getResult().getMessage().isEmpty(), true);
        Fakes.expect("and not to the network", visitor.told.size() + admin.told.size(), 0);

        PlayerChatEvent censored = say(gamer, "you bitch");
        Fakes.expect("a word that would be starred stops the message instead", censored.getResult().isAllowed(), false);

        gamer.told.clear();
        say(visitor, "hello network");
        Fakes.expect("network chat reaches the lobby", admin.toldPlain().toString().contains("hello network"), true);
        Fakes.expect("but nobody on the minigame", gamer.told.size() + staff.told.size(), 0);

        PlayerChatEvent secret = say(staff, "#need help");
        Fakes.expect("staff chat works from the minigame", secret.getResult().isAllowed(), false);
        Fakes.expect("and is heard elsewhere", admin.toldPlain().toString().contains("need help"), true);
        say(admin, "#coming");
        Fakes.expect("and the other way round", staff.toldPlain().toString().contains("coming"), true);
        Fakes.expect("by staff only", gamer.told.size(), 0);

        VelocityNetworkAPI.get().setVanished(staff.id, true);
        PlayerChatEvent hidden = say(staff, "oops");
        Fakes.expect("a vanished player's message is not handed to the server's chat", hidden.getResult().isAllowed(), false);
        VelocityNetworkAPI.get().setVanished(staff.id, false);

        gamer.server = "quiet";
        gamer.told.clear();
        Fakes.expect("anti-spam off: twice the same at once is fine",
                say(gamer, "spam").getResult().isAllowed() | say(gamer, "spam").getResult().isAllowed(), false);
        Fakes.expect("both were sent", gamer.told.size(), 2);
        say(gamer, "bitch");
        Fakes.expect("filter off: nothing starred", gamer.toldPlain().get(2).endsWith("bitch"), true);
        gamer.server = "lobby";
        gamer.told.clear();
        say(gamer, "spam");
        say(gamer, "spam");
        Fakes.expect("on the lobby it is held back", gamer.toldPlain().get(1).startsWith("* Message not sent"), true);
    }

    private static void commands(PunishmentManager punishments) {
        System.out.println("== commands");
        Fakes.Connection gamer = fakes.joinOn("minigames", "Runner");
        CommandExecuteEvent guild = run(gamer, "g Create Wolves");
        Fakes.expect("a listed command goes to the server", guild.getResult().isForwardToServer(), true);
        Fakes.expect("as typed", guild.getResult().getCommand().isEmpty(), true);
        Fakes.expect("one that is not listed stays here", run(gamer, "msg Bob hi").getResult().isAllowed(), true);

        CommandExecuteEvent bad = run(gamer, "m Bob you bitch");
        Fakes.expect("a bad word in it is blocked, since it cannot be starred any more",
                bad.getResult().isAllowed() || bad.getResult().isForwardToServer(), false);
        Fakes.expect("while the proxy's own command is starred",
                run(gamer, "msg Bob you bitch").getResult().getCommand().orElse(""), "msg Bob you *****");

        punishments.punish(PunishmentType.MUTE, gamer.id, gamer.name, null, fakes.proxy.getConsoleCommandSource(),
                "spam", Punishment.PERMANENT).join();
        CommandExecuteEvent muted = run(gamer, "m Bob hi");
        Fakes.expect("muted: not even to the server", muted.getResult().isForwardToServer(), false);
        Fakes.expect("nor in the server's own chat", say(gamer, "let me talk").getResult().isAllowed(), false);

        gamer.server = "lobby";
        Fakes.expect("elsewhere the command is ours", run(gamer, "g").getResult().isAllowed(), true);
        CommandExecuteEvent console = new CommandExecuteEvent(fakes.proxy.getConsoleCommandSource(), "g");
        new BackendCommands().onCommand(console);
        Fakes.expect("the console is on no server", console.getResult().isAllowed(), true);
    }

    private static void joinMessages() {
        System.out.println("== join messages");
        fakes.online.clear();
        Fakes.Connection gamer = fakes.joinOn("minigames", "Gamer");
        Fakes.Connection visitor = fakes.joinOn("lobby", "Visitor");
        Fakes.Connection steve = fakes.joinOn("lobby", "Steve");
        JoinLeaveListener listener = new JoinLeaveListener(fakes.proxy, "<player> joined", "<player> left", "see");
        listener.onServerPostConnect(new ServerPostConnectEvent(steve.player, null));
        fakes.online.remove(steve.id);
        listener.onDisconnect(new DisconnectEvent(steve.player, DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN));
        Fakes.expect("shown on the lobby", visitor.toldPlain(), List.of("Steve joined", "Steve left"));
        Fakes.expect("not on the minigame", gamer.told.size(), 0);
    }

    // ------------------------------------------------------------------------------- helpers

    private static PunishmentManager listeners(Path dir, DatabaseManager database) throws Exception {
        YamlConfig config = yaml(dir, Files.readString(Path.of("velocitynetworkchat/src/main/resources/config.yml")));
        YamlConfig language = yaml(dir, Files.readString(Path.of("velocitynetworkchat/src/main/resources/languages/en-us.yml")));
        Messages messages = new Messages(yaml(dir, Files.readString(Path.of(
                "velocitynetworkmoderation/src/main/resources/languages/en-us.yml"))), "dd.MM.yyyy", "permanent", "Console");

        PunishmentManager punishments = new PunishmentManager(fakes.proxy,
                new PunishmentDao(database, "network_punishments", "network_player_addresses"), messages, "exempt",
                System.getLogger("t"));
        mute = new MuteListener(punishments, messages, List.of("m", "msg"));
        filter = new FilterListener(fakes.proxy, new ChatFilter(fakes.proxy, messages, WordFilter.compile(List.of(
                new WordFilter.Category("insults", WordFilter.Action.CENSOR, false, List.of("bitch"))), List.of(),
                System.getLogger("t")), "*", "", "", List.of(), System::currentTimeMillis, System.getLogger("t")),
                List.of(), List.of("m", "msg"));
        chat = new ChatListener(fakes.proxy, new ChannelManager(config, language), new Ranks(false, ""), null,
                new MentionService(fakes.proxy, null, "<name>", null),
                new ShowcaseService(null, null, language, false, 0, "", 1, List.of()), new PlaceholderResolver(LOG),
                new SenderQueue(), "color", "", new PlayerActions(false, "", "", "", "", List.of()),
                new AntiSpam(60_000, 60_000, true, "velocitynetworkvanish.see", language, System::currentTimeMillis), false);
        return punishments;
    }

    private static PlayerChatEvent say(Fakes.Connection player, String message) {
        PlayerChatEvent event = new PlayerChatEvent(player.player, message);
        mute.onChat(event);
        filter.onChat(event);
        chat.onPlayerChat(event);
        return event;
    }

    private static CommandExecuteEvent run(Fakes.Connection player, String command) {
        CommandExecuteEvent event = new CommandExecuteEvent(player.player, command);
        mute.onCommand(event);
        new BackendCommands().onCommand(event);
        filter.onCommand(event);
        return event;
    }

    private static YamlConfig yaml(Path dir, String text) throws Exception {
        Path file = Files.createTempFile(Files.createDirectories(dir), "c", ".yml");
        Files.writeString(file, text);
        return YamlConfig.load(dir, file.getFileName().toString(), new URLClassLoader(new URL[0], null));
    }

    private ServerRulesCheck() {
    }
}
