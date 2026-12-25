package de.lovinoes.velocitynetworkvotes;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.config.Language;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.util.ChannelGuard;
import de.lovinoes.velocitynetworkvotes.command.VoteCommand;
import de.lovinoes.velocitynetworkvotes.listener.JoinListener;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Plugin(
        id = "velocitynetworkvotes",
        name = "VelocityNetworkVotes",
        version = "@version@",
        description = "Votes from vote sites, with rewards, streaks and vote parties.",
        url = "https://lovinoes.de",
        authors = {"Lovinoes"},
        dependencies = {
                @Dependency(id = "velocitynetworkutilities"),
                @Dependency(id = "playeruuidcachevelocity"),
                @Dependency(id = "velocitynetworkvanish", optional = true)
        }
)
public final class VelocityNetworkVotesPlugin {

    private final ProxyServer proxyServer;
    private final Logger logger;
    private final Path dataDirectory;

    private VoteReceiver receiver;

    @Inject
    public VelocityNetworkVotesPlugin(ProxyServer proxyServer, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxyServer = proxyServer;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        // Before anything that can fail. A backend pays whatever arrives on this channel, and without
        // the guard the proxy would pass on what a modified client writes to it.
        proxyServer.getChannelRegistrar().register(RewardSender.CHANNEL);
        proxyServer.getEventManager().register(this, new ChannelGuard(RewardSender.CHANNEL));

        YamlConfig config = YamlConfig.load(dataDirectory, "config.yml", getClass().getClassLoader());
        YamlConfig language = Language.load(dataDirectory, config, getClass().getClassLoader());

        boolean streaks = config.getBoolean("streaks.enabled", true);
        int partyGoal = config.getBoolean("party.enabled", true) ? Math.max(1, config.getInt("party.goal", 50)) : 0;
        long minGap = Duration.ofHours(Math.max(0, config.getInt("min-hours-between-votes", 11))).toMillis();

        VoteDao dao = new VoteDao(VelocityNetworkAPI.get().database(),
                config.getString("table-prefix", "network_vote_"), ZoneId.systemDefault());
        RewardSender rewards = new RewardSender(proxyServer, logger, dao, config.getStringList("reward-servers"),
                partyGoal, System::currentTimeMillis);
        proxyServer.getEventManager().register(this, rewards);
        proxyServer.getScheduler().buildTask(this, rewards::run).delay(1, TimeUnit.MINUTES)
                .repeat(1, TimeUnit.MINUTES).schedule();

        VoteService service = new VoteService(proxyServer, logger, dao, rewards, language,
                new VoteService.Settings(minGap, config.getBoolean("announcement.enabled", true), streaks, partyGoal),
                System::currentTimeMillis);
        proxyServer.getEventManager().register(this, new JoinListener(dao, rewards,
                config.getBoolean("reminder.enabled", false) ? language.getString("vote.reminder", "") : ""));

        CommandManager commands = proxyServer.getCommandManager();
        commands.register(commands.metaBuilder("vote").aliases("votes").plugin(this).build(),
                new VoteCommand(proxyServer, dao, service, language, links(config), streaks, partyGoal,
                        config.getString("permissions.test", "velocitynetworkvotes.test")));

        listen(config, service);
    }

    /** Without the port everything else still works, so it is reported rather than stopping the plugin. */
    private void listen(YamlConfig config, VoteService service) {
        String host = config.getString("listener.host", "0.0.0.0");
        int port = config.getInt("listener.port", 8192);
        try {
            Path keys = dataDirectory.resolve("keys");
            receiver = new VoteReceiver(VoteKeys.load(keys), config.getBoolean("listener.v1-enabled", true),
                    service::accept, logger);
            receiver.start(host, port);
            logger.info("VelocityNetworkVotes is listening for votes on {}:{}. The key and token for the vote sites are "
                    + "in {}.", host, port, keys);
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            logger.error("NO VOTES WILL ARRIVE: could not listen on {}:{}. Is the port already in use?", host, port, e);
        }
    }

    private List<VoteCommand.Link> links(YamlConfig config) {
        List<VoteCommand.Link> links = new ArrayList<>();
        if (config.get("links") instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> link && link.get("name") != null
                        && String.valueOf(link.get("url")).matches("https?://\\S+")) {
                    links.add(new VoteCommand.Link(String.valueOf(link.get("name")), String.valueOf(link.get("url"))));
                } else {
                    logger.warn("links: {} needs a name and a url that starts with https://; skipping it.", entry);
                }
            }
        }
        return links;
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (receiver != null) {
            receiver.stop();
        }
    }
}
