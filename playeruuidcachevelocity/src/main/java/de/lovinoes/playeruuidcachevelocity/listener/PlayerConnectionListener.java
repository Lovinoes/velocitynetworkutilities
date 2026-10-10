package de.lovinoes.playeruuidcachevelocity.listener;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheAPI;
import de.lovinoes.velocitynetworkutilities.util.Sessions;

public final class PlayerConnectionListener {

    private final ProxyServer proxyServer;

    public PlayerConnectionListener(ProxyServer proxyServer) {
        this.proxyServer = proxyServer;
    }

    @Subscribe
    public void onPostLogin(PostLoginEvent event) {
        var player = event.getPlayer();
        PlayerCacheAPI.get().recordLogin(player.getUniqueId(), player.getUsername());
    }

    /**
     * Only for a session that really ended. A connection refused at login, such as a banned
     * player trying again, or a second login of someone still online, is not that player
     * leaving, and recording it would show them as last seen at a moment they were not here or
     * had not left.
     */
    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        if (Sessions.hadLoggedIn(event) && Sessions.ended(proxyServer, event)) {
            PlayerCacheAPI.get().recordLogout(event.getPlayer().getUniqueId());
        }
    }
}
