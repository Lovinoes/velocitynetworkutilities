import checks.TestDatabase;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheAPI;
import de.lovinoes.playeruuidcachevelocity.TestPlayers;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;
import de.lovinoes.velocitynetworkvotes.RewardSender;
import de.lovinoes.velocitynetworkvotes.Vote;
import de.lovinoes.velocitynetworkvotes.VoteDao;
import de.lovinoes.velocitynetworkvotes.VoteService;
import de.lovinoes.velocitynetworkvotes.command.VoteCommand;
import de.lovinoes.velocitynetworkvotes.listener.JoinListener;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** A vote from arriving to being paid, on a proxy with a server that pays and one that does not. */
public final class VoteFlowCheck {

    private static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.from("network:votes");
    private static final long HOUR = 3_600_000;

    // New in main, since this runs once per database and nobody from the last round may be left.
    private static Fakes fakes;
    private static List<Fakes.Connection> connections;
    private static final AtomicLong CLOCK = new AtomicLong(System.currentTimeMillis());

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        fakes = new Fakes();
        connections = new ArrayList<>();
        fakes.servers.addAll(List.of("survival", "minigames"));
        ServerRules rules = ServerRules.read(yaml(dir, "servers:\n  minigames:\n    disable: [vote-messages]\n"),
                fakes.proxy, LoggerFactory.getLogger("test"));
        try (DatabaseManager database = TestDatabase.open(dir)) {
            new VelocityNetworkAPI(database, new PluginMessagingProvider(), rules);
            PlayerCacheAPI players = TestPlayers.open(database);
            YamlConfig language = yaml(dir, Files.readString(Path.of("velocitynetworkvotes/src/main/resources/languages/en-us.yml")));
            VoteDao dao = new VoteDao(database, "network_vote_", ZoneId.systemDefault());
            RewardSender rewards = new RewardSender(fakes.proxy, LoggerFactory.getLogger("test"), dao, "network:votes",
                    List.of("Survival"), 3, CLOCK::get);
            VoteService service = new VoteService(fakes.proxy, LoggerFactory.getLogger("test"), dao, rewards, language,
                    new VoteService.Settings(11 * HOUR, true, true, 3), CLOCK::get);

            Fakes.Connection steve = fakes.joinOn("minigames", "Steve");
            Fakes.Connection alex = fakes.joinOn("survival", "Alex");
            connections.addAll(List.of(steve, alex));
            for (Fakes.Connection player : connections) {
                players.recordLogin(player.id, player.name).join();
            }

            System.out.println("== a vote");
            service.accept(new Vote("site", "steve"));
            Fakes.expect("announced, with the name as it is written", alex.toldPlain(), List.of("* Steve voted for us. /vote"));
            Fakes.expect("not where vote messages are off", steve.told.size(), 0);
            settle(dao);
            Fakes.expect("nothing is paid on a server that is not listed", rewardsSentTo(steve).size(), 0);
            steve.server = "survival";
            rewards.run();
            Fakes.waitUntil(() -> rewardsSentTo(steve).size() == 2);
            List<Long> ids = rewardsSentTo(steve);
            Fakes.expect("but as soon as they are on one that is", ids.size(), 2);
            rewards.run();
            Fakes.waitUntil(() -> rewardsSentTo(steve).size() == 4);
            Fakes.expect("again while not confirmed, with the same numbers",
                    rewardsSentTo(steve).subList(2, 4), ids);

            System.out.println("== confirming");
            rewards.onPluginMessage(message(steve.player, steve, ids.getFirst()));
            settle(dao);
            Fakes.expect("a player cannot confirm or ask for anything", dao.openRewards(List.of(steve.id)).join().size(), 2);
            Fakes.expect("and it does not reach the server", message(steve.player, steve, 1L, rewards).getResult().isAllowed(), false);
            rewards.onPluginMessage(message(alex.connection(), steve, ids.getFirst()));
            settle(dao);
            Fakes.expect("nor can somebody else's connection", dao.openRewards(List.of(steve.id)).join().size(), 2);
            PluginMessageEvent garbage = new PluginMessageEvent(steve.connection(), steve.player, CHANNEL, new byte[] {101, 1});
            rewards.onPluginMessage(garbage);
            Fakes.expect("half a message is survived", garbage.getResult().isAllowed(), false);
            ids.forEach(id -> rewards.onPluginMessage(message(steve.connection(), steve, id)));
            Fakes.waitUntil(() -> dao.openRewards(List.of(steve.id)).join().isEmpty());
            Fakes.expect("the server can", dao.openRewards(List.of(steve.id)).join().size(), 0);

            System.out.println("== votes that do not count");
            alex.told.clear();
            service.accept(new Vote("site", "Steve"));
            service.accept(new Vote("site", ".Nobody"));
            service.accept(new Vote("site", "<click:run_command:/op>"));
            service.accept(new Vote("site", ""));
            Fakes.expect("say nothing and are not an error", alex.told.size(), 0);

            System.out.println("== party, with someone offline");
            fakes.online.remove(steve.id);
            service.accept(new Vote("other", "Steve"));
            service.accept(new Vote("site", "Alex"));
            Fakes.expect("announced at the goal", alex.toldPlain().getLast(),
                    "* Vote party! 3 votes reached, everyone online gets a reward.");
            Fakes.expect("kept for who is offline", dao.openRewards(List.of(steve.id)).join().size(), 1);
            Fakes.waitUntil(() -> rewardsSentTo(alex).stream().distinct().count() == 3);
            Fakes.expect("vote, first day and party for who is online", rewardsSentTo(alex).stream().distinct().count(), 3L);

            System.out.println("== numbers for the servers");
            quiet();
            alex.sent.clear();
            steve.sent.clear();
            fakes.online.put(steve.id, steve.player);
            rewards.sendState();
            quiet();
            Fakes.expect("one message per server, not per player", alex.sent.size() + steve.sent.size(), 1);

            commands(dao, service, language, steve);
            reminder(dao, rewards, language);
        }
        Fakes.finish();
    }

    private static void commands(VoteDao dao, VoteService service, YamlConfig language, Fakes.Connection steve) throws Exception {
        System.out.println("== /vote");
        VoteCommand command = new VoteCommand(fakes.proxy, dao, service, language,
                List.of(new VoteCommand.Link("Site <red>", "https://example.com/?a=1")), true, 3, "vote.test");
        steve.told.clear();
        command.execute(Fakes.invocation(steve.player, "vote"));
        Fakes.waitUntil(() -> steve.told.size() == 5);
        Fakes.expect("the links, then the numbers", steve.toldPlain().subList(0, 2),
                List.of("Vote for us and get a reward:", " » Site <red>"));
        Fakes.expect("the link opens the page", steve.told.get(1).clickEvent().toString().contains("https://example.com/?a=1"), true);
        Fakes.expect("and all numbers", steve.toldPlain().subList(2, 5).stream().sorted().toList(),
                List.of("Days in a row: 1", "Vote party: 0 of 3 votes", "Your votes: 2 this month, 2 in total"));

        steve.told.clear();
        command.execute(Fakes.invocation(steve.player, "vote", "top"));
        Fakes.waitUntil(() -> steve.told.size() == 3);
        Fakes.expect("top", steve.toldPlain(), List.of("Most votes this month:", " 1. Steve 2", " 2. Alex 1"));

        steve.told.clear();
        command.execute(Fakes.invocation(steve.player, "vote", "test", "Steve"));
        Fakes.expect("testing needs a permission, and stays unmentioned", steve.toldPlain(), List.of("» /vote [top]"));
        Fakes.expect("nor is it suggested", command.suggestAsync(Fakes.invocation(steve.player, "vote", "")).join(), List.of("top"));
        Fakes.Connection staff = fakes.joinOn("survival", "Staff", "vote.test");
        command.execute(Fakes.invocation(staff.player, "vote", "test", "Steve"));
        Fakes.waitUntil(() -> staff.toldPlain().contains("* Sent a test vote for \"Steve\"."));
        Fakes.expect("staff can, as often as they like", staff.toldPlain().getLast(), "* Sent a test vote for \"Steve\".");
        command.execute(Fakes.invocation(staff.player, "vote", "test", ".Nobody"));
        Fakes.waitUntil(() -> staff.toldPlain().getLast().contains("Nobody"));
        Fakes.expect("nobody by that name", staff.toldPlain().getLast(), "* No player named \".Nobody\" was found.");
    }

    private static void reminder(VoteDao dao, RewardSender rewards, YamlConfig language) throws Exception {
        System.out.println("== reminder");
        Fakes.Connection fresh = fakes.joinOn("survival", "Fresh");
        new JoinListener(dao, rewards, "").onServerPostConnect(new ServerPostConnectEvent(fresh.player, null));
        JoinListener listener = new JoinListener(dao, rewards, language.getString("vote.reminder", ""));
        listener.onServerPostConnect(new ServerPostConnectEvent(fresh.player, null));
        Fakes.waitUntil(() -> !fresh.told.isEmpty());
        settle(dao);
        Fakes.expect("only if switched on", fresh.toldPlain(), List.of("* You have not voted today. [Vote]"));
        Fakes.Connection alex = new Fakes.Connection(fakes.proxy.getPlayer("Alex").orElseThrow().getUniqueId(), "Alex",
                "1.1.1.1", java.util.Set.of());
        alex.server = "survival";
        listener.onServerPostConnect(new ServerPostConnectEvent(alex.player, null));
        fresh.server = "minigames";
        listener.onServerPostConnect(new ServerPostConnectEvent(fresh.player, null));
        settle(dao);
        Fakes.expect("not for who has voted today, nor where vote messages are off", List.of(alex.toldPlain(), fresh.toldPlain()),
                List.of(List.of(), List.of("* You have not voted today. [Vote]")));
    }

    /** Until nothing has been sent to any server for a while, since the numbers go out on their own time. */
    private static void quiet() throws InterruptedException {
        for (int before = -1, now = messages(); before != now; now = messages()) {
            before = now;
            Thread.sleep(300);
        }
    }

    private static int messages() {
        return connections.stream().mapToInt(connection -> connection.sent.size()).sum();
    }

    /** Everything asked of the database so far has been answered and acted on. */
    private static void settle(VoteDao dao) throws InterruptedException {
        dao.partyVotes().join();
        Thread.sleep(150);
    }

    private static List<Long> rewardsSentTo(Fakes.Connection player) {
        return player.sent.stream().filter(bytes -> bytes[0] == 1).map(bytes -> ByteBuffer.wrap(bytes).getLong(1)).toList();
    }

    private static PluginMessageEvent message(Object source, Fakes.Connection target, long id) {
        boolean backend = source instanceof ServerConnection;
        return new PluginMessageEvent((com.velocitypowered.api.proxy.messages.ChannelMessageSource) source,
                backend ? target.player : target.connection(), CHANNEL,
                ByteBuffer.allocate(9).put((byte) 101).putLong(id).array());
    }

    private static PluginMessageEvent message(Object source, Fakes.Connection target, long id, RewardSender rewards) {
        PluginMessageEvent event = message(source, target, id);
        rewards.onPluginMessage(event);
        return event;
    }

    private static YamlConfig yaml(Path dir, String text) throws Exception {
        Path file = Files.createTempFile(Files.createDirectories(dir), "c", ".yml");
        Files.writeString(file, text);
        return YamlConfig.load(dir, file.getFileName().toString(), new URLClassLoader(new URL[0], null));
    }

    private VoteFlowCheck() {
    }
}
