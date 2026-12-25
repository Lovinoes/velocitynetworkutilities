import de.lovinoes.papernetworkvotes.Placeholders;
import de.lovinoes.papernetworkvotes.VoteListener;
import de.lovinoes.velocitynetworkvotes.Protocol;
import de.lovinoes.velocitynetworkvotes.VoteDao.Kind;
import de.lovinoes.velocitynetworkvotes.VoteDao.Reward;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stats;
import de.lovinoes.velocitynetworkvotes.VoteDao.Top;
import org.bukkit.Server;
import org.bukkit.command.CommandException;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.IntStream;

/** What a backend does with votes: pay once, confirm, and answer placeholders. The proxy's own code writes the messages. */
public final class VotesOnPaperCheck {

    private static final Map<UUID, Player> ONLINE = new HashMap<>();
    private static final List<String> RAN = new ArrayList<>();
    private static final List<Long> CONFIRMED = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        BukkitScheduler scheduler = Fakes.fake(BukkitScheduler.class, (method, arguments) -> {
            if (method.equals("runTask") && arguments[1] instanceof Runnable task) {
                task.run();
            }
            return null;
        });
        ConsoleCommandSender console = Fakes.fake(ConsoleCommandSender.class, (method, arguments) -> null);
        Fakes.bukkit(Fakes.fake(Server.class, (method, arguments) -> switch (method) {
            case "getScheduler" -> scheduler;
            case "getPlayer" -> ONLINE.get((UUID) arguments[0]);
            case "getConsoleSender" -> console;
            case "dispatchCommand" -> {
                Fakes.expect("run by the console", arguments[0] == console, true);
                RAN.add((String) arguments[1]);
                if (arguments[1].equals("broken")) {
                    throw new CommandException("broken");
                }
                yield !arguments[1].equals("missing");
            }
            default -> null;
        }));
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("""
                rewards:
                  vote: ["give <player> diamond", "broken", "missing", "log <uuid>"]
                  party: []
                  streaks:
                    3: ["say <player> <streak>"]
                """);
        Plugin plugin = Fakes.fake(Plugin.class, (method, arguments) -> switch (method) {
            case "getLogger" -> Logger.getLogger("test");
            case "getConfig" -> config;
            default -> null;
        });
        Placeholders placeholders = new Placeholders();
        VoteListener listener = new VoteListener(plugin, placeholders);
        Player steve = player("Steve");
        Player alex = player("Alex");

        System.out.println("== paying");
        send(listener, steve, new Reward(10, steve.getUniqueId(), Kind.VOTE, 1));
        Fakes.expect("every command, even after one that fails", RAN,
                List.of("give Steve diamond", "broken", "missing", "log " + steve.getUniqueId()));
        Fakes.expect("confirmed", CONFIRMED, List.of(10L));
        RAN.clear();
        send(listener, steve, new Reward(10, steve.getUniqueId(), Kind.VOTE, 1));
        Fakes.expect("sent again: not paid again", RAN, List.of());
        Fakes.expect("but confirmed again", CONFIRMED, List.of(10L, 10L));
        send(listener, alex, new Reward(9, alex.getUniqueId(), Kind.STREAK, 3));
        Fakes.expect("each player has their own", RAN, List.of("say Alex 3"));
        RAN.clear();
        send(listener, alex, new Reward(11, alex.getUniqueId(), Kind.STREAK, 4));
        send(listener, alex, new Reward(12, alex.getUniqueId(), Kind.PARTY, 1));
        Fakes.expect("a day and a party without a reward run nothing", RAN, List.of());
        Fakes.expect("and are done all the same", CONFIRMED.subList(3, 5), List.of(11L, 12L));

        CONFIRMED.clear();
        ONLINE.remove(steve.getUniqueId());
        send(listener, steve, new Reward(13, steve.getUniqueId(), Kind.VOTE, 1));
        Fakes.expect("gone in between: neither paid nor confirmed", RAN.size() + CONFIRMED.size(), 0);
        ONLINE.put(steve.getUniqueId(), steve);
        listener.onPluginMessageReceived("network:votes", steve, new byte[] {1, 2});
        listener.onPluginMessageReceived("network:votes", steve, new byte[] {77});
        listener.onPluginMessageReceived("network:votes", steve, new byte[0]);
        Fakes.expect("rubbish is survived", RAN.size() + CONFIRMED.size(), 0);

        System.out.println("== placeholders");
        Fakes.expect("before anything arrived", ask(placeholders, steve, "total", "party_left", "top_1_name", "top_1_votes"),
                List.of("0", "0", "-", "0"));
        List<Top> top = IntStream.rangeClosed(1, 10).mapToObj(i -> new Top("P" + i, 100 - i)).toList();
        listener.onPluginMessageReceived("network:votes", alex, Protocol.state(12, 50, top,
                Map.of(steve.getUniqueId(), new Stats(30, 4, 2, true), alex.getUniqueId(), Stats.NONE)));
        Fakes.expect("their own numbers", ask(placeholders, steve, "total", "month", "streak"), List.of("30", "4", "2"));
        Fakes.expect("the party", ask(placeholders, null, "party_votes", "party_goal", "party_left"), List.of("12", "50", "38"));
        Fakes.expect("the top", ask(placeholders, null, "top_1_name", "top_10_name", "top_10_votes"), List.of("P1", "P10", "90"));
        Fakes.expect("nobody in particular", placeholders.get(null, "total"), "0");
        Fakes.expect("nothing by that name", java.util.Arrays.asList(placeholders.get(null, "top_11_name"),
                placeholders.get(null, "top_0_name"), placeholders.get(null, "nonsense")), java.util.Arrays.asList(null, null, null));
        ONLINE.remove(steve.getUniqueId());
        listener.onPluginMessageReceived("network:votes", alex, Protocol.state(0, 0, List.of(), Map.of()));
        Fakes.expect("whoever left is forgotten", placeholders.get(steve.getUniqueId(), "total"), "0");
        Fakes.expect("no parties", placeholders.get(null, "party_left"), "0");

        System.out.println("== size");
        Map<UUID, Stats> many = new HashMap<>();
        IntStream.range(0, 500).forEach(i -> many.put(UUID.randomUUID(), new Stats(1, 1, 1, true)));
        List<Top> longNames = IntStream.range(0, 10).mapToObj(i -> new Top("x".repeat(16), i)).toList();
        Fakes.expect("the largest message still fits", Protocol.state(1, 1, longNames, many).length < 32767, true);

        System.out.println("== shipped config");
        YamlConfiguration shipped = YamlConfiguration.loadConfiguration(
                Path.of("papernetworkvotes/src/main/resources/config.yml").toFile());
        Fakes.expect("has a reward for each kind", List.of("vote", "party", "streaks.3", "streaks.7", "streaks.30").stream()
                .allMatch(kind -> shipped.getStringList("rewards." + kind).size() == 1), true);
        ONLINE.clear();
        RAN.clear();
        CONFIRMED.clear();
        Fakes.finish();
    }

    private static void send(VoteListener listener, Player player, Reward reward) {
        listener.onPluginMessageReceived("network:votes", player, Protocol.reward(reward));
    }

    private static List<String> ask(Placeholders placeholders, Player player, String... names) {
        return java.util.Arrays.stream(names)
                .map(name -> placeholders.get(player == null ? null : player.getUniqueId(), name)).toList();
    }

    private static Player player(String name) {
        UUID id = UUID.randomUUID();
        Map<Object, Object> data = new HashMap<>();
        PersistentDataContainer container = Fakes.fake(PersistentDataContainer.class, (method, arguments) -> switch (method) {
            case "getOrDefault" -> data.getOrDefault(arguments[0], arguments[2]);
            case "set" -> data.put(arguments[0], arguments[2]);
            default -> null;
        });
        Player player = Fakes.fake(Player.class, (method, arguments) -> switch (method) {
            case "getUniqueId" -> id;
            case "getName", "toString" -> name;
            case "getPersistentDataContainer" -> container;
            case "sendPluginMessage" -> {
                ByteBuffer answer = ByteBuffer.wrap((byte[]) arguments[2]);
                Fakes.expect("the answer the proxy expects", answer.get(), Protocol.PAID);
                CONFIRMED.add(answer.getLong());
                yield null;
            }
            default -> null;
        });
        ONLINE.put(id, player);
        return player;
    }

    private VotesOnPaperCheck() {
    }
}
