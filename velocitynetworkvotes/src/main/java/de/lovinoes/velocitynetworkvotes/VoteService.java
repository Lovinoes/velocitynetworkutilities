package de.lovinoes.velocitynetworkvotes;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheAPI;
import de.lovinoes.playeruuidcachevelocity.PlayerRecord;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkvotes.VoteDao.Rules;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stored;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.slf4j.Logger;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/** What happens when somebody has voted: it is stored, announced, and paid. */
public final class VoteService {

    /** Letters, digits and what Bedrock and offline names may add. Anything else is no player's name. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.*-]{1,16}");

    /** @param partyGoal votes until a party, or 0 for no parties */
    public record Settings(long minGapMillis, boolean announce, boolean streaks, int partyGoal) {
    }

    private final ProxyServer proxyServer;
    private final Logger logger;
    private final VoteDao dao;
    private final RewardSender rewards;
    private final YamlConfig language;
    private final Settings settings;
    private final LongSupplier clock;

    public VoteService(ProxyServer proxyServer, Logger logger, VoteDao dao, RewardSender rewards, YamlConfig language,
                       Settings settings, LongSupplier clock) {
        this.proxyServer = proxyServer;
        this.logger = logger;
        this.dao = dao;
        this.rewards = rewards;
        this.language = language;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * A vote from a vote site. Returns once it is stored, and throws when it could not be, so the
     * site knows to send it again. One that can never count, such as for a name nobody has, is
     * logged and taken as done: sending that again would change nothing.
     */
    public void accept(Vote vote) {
        if (!NAME.matcher(vote.username()).matches()) {
            logger.info("Ignoring a vote from {} for '{}', which is not a player name.", vote.service(), vote.username());
            return;
        }
        Optional<PlayerRecord> player = PlayerCacheAPI.get().resolve(vote.username()).join();
        if (player.isEmpty()) {
            logger.info("Ignoring a vote from {} for '{}': there is no such player.", vote.service(), vote.username());
            return;
        }
        record(player.get().uuid(), player.get().username(), vote.service(), settings.minGapMillis());
    }

    /**
     * One at a time, because whether a vote comes too soon depends on the one before it, and two
     * copies of the same vote may well arrive together.
     *
     * @return false when it came too soon after the last one from the same site
     */
    public synchronized boolean record(UUID player, String username, String service, long minGapMillis) {
        List<UUID> online = proxyServer.getAllPlayers().stream().map(Player::getUniqueId).toList();
        Stored stored = dao.store(player, username, service, clock.getAsLong(),
                new Rules(minGapMillis, settings.streaks(), settings.partyGoal(), online)).join();
        if (!stored.counted()) {
            logger.info("Ignoring a vote from {} for {}: the last one there was too recent.", service, username);
            return false;
        }
        logger.info("{} voted on {}.", username, service);
        if (settings.announce()) {
            broadcast("vote.announcement", Placeholder.unparsed("player", username),
                    Placeholder.unparsed("service", service));
        }
        if (stored.party()) {
            broadcast("party.started", Placeholder.unparsed("goal", String.valueOf(settings.partyGoal())));
        }
        rewards.run();
        return true;
    }

    private void broadcast(String path, TagResolver... placeholders) {
        String text = language.getString(path, "");
        if (text.isBlank()) {
            return;
        }
        Component message = ChatColorParser.parse(text, placeholders);
        for (Player player : proxyServer.getAllPlayers()) {
            if (!VelocityNetworkAPI.get().serverRules().isOff(player, ServerRules.Feature.VOTE_MESSAGES)) {
                player.sendMessage(message);
            }
        }
    }
}
