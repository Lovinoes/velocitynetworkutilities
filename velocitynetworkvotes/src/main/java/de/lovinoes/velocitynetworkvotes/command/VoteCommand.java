package de.lovinoes.velocitynetworkvotes.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheAPI;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.util.PlayerSuggestions;
import de.lovinoes.velocitynetworkvotes.RewardSender;
import de.lovinoes.velocitynetworkvotes.VoteDao;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stats;
import de.lovinoes.velocitynetworkvotes.VoteDao.Top;
import de.lovinoes.velocitynetworkvotes.VoteService;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * <pre>
 * /vote                 where to vote, and what the player has so far
 * /vote top             who voted most this month
 * /vote test &lt;player&gt;   a vote as if it came from a site, for staff
 * </pre>
 */
public final class VoteCommand implements SimpleCommand {

    /** A vote site as configured. */
    public record Link(String name, String url) {
    }

    private final ProxyServer proxyServer;
    private final VoteDao dao;
    private final VoteService service;
    private final YamlConfig language;
    private final List<Link> links;
    private final boolean streaks;
    private final int partyGoal;
    private final String testPermission;

    public VoteCommand(ProxyServer proxyServer, VoteDao dao, VoteService service, YamlConfig language, List<Link> links,
                       boolean streaks, int partyGoal, String testPermission) {
        this.proxyServer = proxyServer;
        this.dao = dao;
        this.service = service;
        this.language = language;
        this.links = List.copyOf(links);
        this.streaks = streaks;
        this.partyGoal = partyGoal;
        this.testPermission = testPermission;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        if (args.length == 0) {
            showLinks(source);
        } else if (args.length == 1 && args[0].equalsIgnoreCase("top")) {
            showTop(source);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("test") && mayTest(source)) {
            test(source, args[1]);
        } else {
            tell(source, mayTest(source) ? "commands.usage-staff" : "commands.usage");
        }
    }

    private void showLinks(CommandSource source) {
        tell(source, "commands.header");
        for (Link link : links) {
            String format = language.getString("commands.link", "");
            // The click is added here, because a placeholder inside a click tag is not replaced.
            source.sendMessage(ChatColorParser.parse(format, Placeholder.unparsed("name", link.name()),
                    Placeholder.unparsed("url", link.url())).clickEvent(ClickEvent.openUrl(link.url())));
        }
        if (partyGoal > 0) {
            dao.partyVotes().thenAccept(votes -> tell(source, "commands.party",
                    number("votes", votes), number("goal", partyGoal), number("left", partyGoal - votes)));
        }
        if (source instanceof Player player) {
            dao.stats(List.of(player.getUniqueId()), System.currentTimeMillis()).thenAccept(all -> {
                Stats stats = all.getOrDefault(player.getUniqueId(), Stats.NONE);
                tell(source, "commands.own", number("total", stats.total()), number("month", stats.month()));
                if (streaks) {
                    tell(source, "commands.streak", number("streak", stats.streak()));
                }
            });
        }
    }

    private void showTop(CommandSource source) {
        dao.top(RewardSender.TOP_SIZE, System.currentTimeMillis()).thenAccept(top -> {
            if (top.isEmpty()) {
                tell(source, "commands.top-empty");
                return;
            }
            tell(source, "commands.top-header");
            for (int i = 0; i < top.size(); i++) {
                Top entry = top.get(i);
                tell(source, "commands.top-entry", number("place", i + 1), number("votes", entry.votes()),
                        Placeholder.unparsed("player", entry.username()));
            }
        }).exceptionally(failure -> failed(source));
    }

    private void test(CommandSource source, String name) {
        PlayerCacheAPI.get().resolve(name).thenAcceptAsync(player -> {
            if (player.isEmpty()) {
                tell(source, "commands.player-not-found", Placeholder.unparsed("target", name));
                return;
            }
            // Never too soon, so it can be tried as often as needed.
            service.record(player.get().uuid(), player.get().username(), "test", 0);
            tell(source, "commands.test-done", Placeholder.unparsed("player", player.get().username()));
        }).exceptionally(failure -> failed(source));
    }

    private Void failed(CommandSource source) {
        tell(source, "commands.failed");
        return null;
    }

    private boolean mayTest(CommandSource source) {
        return source.hasPermission(testPermission);
    }

    private void tell(CommandSource source, String path, TagResolver... placeholders) {
        String text = language.getString(path, "");
        if (!text.isBlank()) {
            source.sendMessage(ChatColorParser.parse(text, placeholders));
        }
    }

    private static TagResolver number(String name, int value) {
        return Placeholder.unparsed(name, String.valueOf(value));
    }

    @Override
    public CompletableFuture<List<String>> suggestAsync(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length == 2 && args[0].equalsIgnoreCase("test") && mayTest(invocation.source())) {
            return CompletableFuture.completedFuture(PlayerSuggestions.matching(proxyServer, invocation.source(), args[1],
                    VelocityNetworkAPI.get().seeVanishedPermission()));
        }
        if (args.length > 1) {
            return CompletableFuture.completedFuture(List.of());
        }
        String partial = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        return CompletableFuture.completedFuture((mayTest(invocation.source()) ? Stream.of("top", "test") : Stream.of("top"))
                .filter(option -> option.startsWith(partial)).toList());
    }
}
