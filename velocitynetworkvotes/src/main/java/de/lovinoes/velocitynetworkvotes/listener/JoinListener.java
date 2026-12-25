package de.lovinoes.velocitynetworkvotes.listener;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkvotes.RewardSender;
import de.lovinoes.velocitynetworkvotes.VoteDao;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stats;

import java.util.List;

/** Gives a server its numbers as soon as somebody is there to see them, and reminds players to vote. */
public final class JoinListener {

    private final VoteDao dao;
    private final RewardSender rewards;
    private final String reminder;

    /** @param reminder shown to whoever has not voted today when they join, or blank for none */
    public JoinListener(VoteDao dao, RewardSender rewards, String reminder) {
        this.dao = dao;
        this.rewards = rewards;
        this.reminder = reminder;
    }

    @Subscribe
    public void onServerPostConnect(ServerPostConnectEvent event) {
        rewards.sendState();
        Player player = event.getPlayer();
        // Only on joining the network, not on every change of server.
        if (reminder.isBlank() || event.getPreviousServer() != null
                || VelocityNetworkAPI.get().serverRules().isOff(player, ServerRules.Feature.VOTE_MESSAGES)) {
            return;
        }
        dao.stats(List.of(player.getUniqueId()), System.currentTimeMillis()).thenAccept(stats -> {
            if (!stats.getOrDefault(player.getUniqueId(), Stats.NONE).votedToday()) {
                player.sendMessage(ChatColorParser.parse(reminder));
            }
        });
    }
}
