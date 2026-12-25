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
     * Not for a second login of someone still online, which the proxy turned away: they have
     * not left. PlayerCacheDao leaves out connections that never got past the login.
     */
    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        if (Sessions.ended(proxyServer, event)) {
            PlayerCacheAPI.get().recordLogout(event.getPlayer().getUniqueId());
        }
    }
}
