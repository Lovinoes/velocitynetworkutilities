package de.lovinoes.velocitynetworkchat.listener;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.velocitynetworkchat.AntiSpam;
import de.lovinoes.velocitynetworkchat.ChannelManager;
import de.lovinoes.velocitynetworkchat.PrivateMessageManager;
import de.lovinoes.velocitynetworkchat.SenderQueue;
import de.lovinoes.velocitynetworkchat.VaultDataCache;
import de.lovinoes.velocitynetworkchat.showcase.ShowcaseService;
import de.lovinoes.velocitynetworkutilities.util.Sessions;

import java.util.UUID;

/**
 * Everything this plugin remembers per player lives in memory and is keyed by UUID: the active
 * channel, the /r reply target, the showcase cooldown, the anti-spam timer, the rank cache and the message queue. Without
 * this they would accumulate one stale entry per player who has ever connected, for the life of the proxy.
 */
public final class SessionCleanupListener {

    private final ProxyServer proxyServer;
    private final ChannelManager channelManager;
    private final PrivateMessageManager privateMessageManager;
    private final ShowcaseService showcaseService;
    private final SenderQueue senderQueue;
    private final AntiSpam antiSpam;
    private final VaultDataCache vaultDataCache;

    public SessionCleanupListener(ProxyServer proxyServer, ChannelManager channelManager,
                                  PrivateMessageManager privateMessageManager,
                                  ShowcaseService showcaseService, SenderQueue senderQueue, AntiSpam antiSpam,
                                  VaultDataCache vaultDataCache) {
        this.proxyServer = proxyServer;
        this.vaultDataCache = vaultDataCache;
        this.channelManager = channelManager;
        this.privateMessageManager = privateMessageManager;
        this.showcaseService = showcaseService;
        this.senderQueue = senderQueue;
        this.antiSpam = antiSpam;
    }

    /**
     * Only once the player is really gone. A second login of someone still online is turned away
     * and fires this too, with their UUID, and must not reset the channel, reply target and
     * cooldowns of the one who is still playing.
     */
    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        if (!Sessions.ended(proxyServer, event)) {
            return;
        }
        UUID player = event.getPlayer().getUniqueId();
        channelManager.clearActiveChannel(player);
        privateMessageManager.clearSession(player);
        showcaseService.forget(player);
        senderQueue.forget(player);
        antiSpam.forget(player);
        vaultDataCache.forget(player);
    }

    /** Loads the rank prefix ahead of the first message, so it is there from the start. */
    @Subscribe
    public void onPostLogin(PostLoginEvent event) {
        vaultDataCache.preload(event.getPlayer().getUniqueId());
    }
}
