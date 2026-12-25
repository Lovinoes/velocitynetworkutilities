package de.lovinoes.velocitynetworkvotes;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import de.lovinoes.velocitynetworkvotes.VoteDao.Reward;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stats;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * Has the backends pay what is owed, and tells them the numbers their placeholders show.
 *
 * A reward stays in the database until a backend confirms it. {@link #run} looks for open ones
 * after every vote and once a minute, and that alone covers a player who was offline, one on a
 * server that pays nothing, and a server that was down: the next round simply finds it again.
 * Sending one twice is harmless, since the backend remembers what it has paid.
 */
public final class RewardSender {

    public static final int TOP_SIZE = 10;
    /** So that a message stays well below the 32767 bytes a backend accepts. */
    private static final int PLAYERS_PER_MESSAGE = 500;

    /** How long a backend may take to confirm before it counts as not answering. */
    private static final long CONFIRM_MILLIS = 30_000;

    private final ProxyServer proxyServer;
    private final Logger logger;
    private final VoteDao dao;
    private final ChannelIdentifier channel;
    private final Set<String> rewardServers;
    private final int partyGoal;
    private final LongSupplier clock;

    private record Sent(String server, long at) {
    }

    /** Where each reward was first sent and when, to notice a server that never confirms any. */
    private final Map<Long, Sent> sentTo = new ConcurrentHashMap<>();
    private final Set<String> warnedServers = ConcurrentHashMap.newKeySet();

    /** @param rewardServers names of the servers that pay, or none for all of them */
    public RewardSender(ProxyServer proxyServer, Logger logger, VoteDao dao, String channelName,
                        Collection<String> rewardServers, int partyGoal, LongSupplier clock) {
        this.proxyServer = proxyServer;
        this.logger = logger;
        this.dao = dao;
        this.channel = MinecraftChannelIdentifier.from(channelName);
        this.rewardServers = rewardServers.stream().map(name -> name.strip().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.partyGoal = partyGoal;
        this.clock = clock;
    }

    public void start() {
        proxyServer.getChannelRegistrar().register(channel);
    }

    public void stop() {
        proxyServer.getChannelRegistrar().unregister(channel);
    }

    public void run() {
        payOpenRewards();
        sendState();
    }

    private void payOpenRewards() {
        List<UUID> payable = proxyServer.getAllPlayers().stream()
                .filter(player -> player.getCurrentServer().filter(this::pays).isPresent())
                .map(Player::getUniqueId)
                .toList();
        if (payable.isEmpty()) {
            return;
        }
        dao.openRewards(payable).thenAccept(open -> open.forEach(this::send));
    }

    private boolean pays(ServerConnection connection) {
        return rewardServers.isEmpty()
                || rewardServers.contains(connection.getServerInfo().getName().toLowerCase(Locale.ROOT));
    }

    private void send(Reward reward) {
        proxyServer.getPlayer(reward.player()).flatMap(Player::getCurrentServer).filter(this::pays).ifPresent(connection -> {
            String server = connection.getServerInfo().getName();
            long now = clock.getAsLong();
            Sent first = sentTo.compute(reward.id(), (id, sent) ->
                    sent == null || !sent.server().equals(server) ? new Sent(server, now) : sent);
            // Not simply the second time: several votes in one second send an open reward again each time.
            if (now - first.at() >= CONFIRM_MILLIS && warnedServers.add(server)) {
                logger.warn("Server '{}' has not confirmed a vote reward. Is PaperNetworkVotes installed there? The "
                        + "reward is kept and tried again every minute. List only the servers that pay rewards under "
                        + "reward-servers to leave this one out.", server);
            }
            connection.sendPluginMessage(channel, Protocol.reward(reward));
        });
    }

    /** To every server with somebody on it. Without anyone there is no way to reach it, and nobody to see it. */
    public void sendState() {
        Map<String, List<Player>> byServer = proxyServer.getAllPlayers().stream()
                .filter(player -> player.getCurrentServer().isPresent())
                .collect(Collectors.groupingBy(player ->
                        player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("")));
        if (byServer.isEmpty()) {
            return;
        }
        long now = clock.getAsLong();
        List<UUID> everyone = byServer.values().stream().flatMap(List::stream).map(Player::getUniqueId).toList();
        dao.partyVotes().thenCombine(dao.top(TOP_SIZE, now), Map::entry).thenCombine(dao.stats(everyone, now),
                (partyAndTop, stats) -> {
                    byServer.values().forEach(players -> {
                        for (int i = 0; i < players.size(); i += PLAYERS_PER_MESSAGE) {
                            List<Player> part = players.subList(i, Math.min(players.size(), i + PLAYERS_PER_MESSAGE));
                            Map<UUID, Stats> theirs = new HashMap<>();
                            part.forEach(player -> theirs.put(player.getUniqueId(),
                                    stats.getOrDefault(player.getUniqueId(), Stats.NONE)));
                            byte[] message = Protocol.state(partyAndTop.getKey(), partyGoal, partyAndTop.getValue(), theirs);
                            part.stream().flatMap(player -> player.getCurrentServer().stream()).findFirst()
                                    .ifPresent(connection -> connection.sendPluginMessage(channel, message));
                        }
                    });
                    return null;
                });
    }

    /** Last, so that no other plugin can set the result back to forward after this has decided. */
    @Subscribe(priority = -32767)
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().equals(channel)) {
            return;
        }
        // Never passed on in either direction: a client that could write to this channel could
        // have a backend pay it whatever it likes.
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (!(event.getSource() instanceof ServerConnection connection)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(event.getData()))) {
            if (in.readByte() == Protocol.PAID) {
                long id = in.readLong();
                sentTo.remove(id);
                warnedServers.remove(connection.getServerInfo().getName());
                dao.rewardPaid(id, connection.getPlayer().getUniqueId());
            }
        } catch (IOException e) {
            logger.warn("Server '{}' sent a malformed message on {}.", connection.getServerInfo().getName(), channel.getId());
        }
    }
}
