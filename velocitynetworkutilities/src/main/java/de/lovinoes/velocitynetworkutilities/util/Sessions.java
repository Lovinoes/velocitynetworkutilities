package de.lovinoes.velocitynetworkutilities.util;

import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;

/**
 * Tells a player leaving apart from a connection that merely carried their UUID.
 *
 * Velocity fires DisconnectEvent for every connection that goes away, and that is not always the
 * player: when someone who is online logs in a second time with the same account, the proxy
 * turns the second connection away and fires the event for it, with the same UUID, while the
 * first one plays on. Anything kept per UUID and dropped on that event would be dropped for a
 * player who never left. For a mute that is a way out of it, and for the leave message it is a
 * leave that did not happen.
 */
public final class Sessions {

    private Sessions() {
    }

    /**
     * Whether nobody with this player's UUID is on the proxy any more, so what is remembered for
     * that UUID can go.
     *
     * Compared by connection rather than by the event's login status. With kick-existing-players
     * set in velocity.toml it is the older connection that goes and the newer one that stays, and
     * the status alone does not say which of the two is still there.
     */
    public static boolean ended(ProxyServer proxyServer, DisconnectEvent event) {
        Player player = event.getPlayer();
        return proxyServer.getPlayer(player.getUniqueId())
                .map(online -> online == player)
                .orElse(true);
    }

    /**
     * Whether this connection ever got as far as being a player on the proxy. One refused while
     * logging in, a banned player for one, never did, and has no session to record the end of.
     */
    public static boolean hadLoggedIn(DisconnectEvent event) {
        DisconnectEvent.LoginStatus status = event.getLoginStatus();
        return status == DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN
                || status == DisconnectEvent.LoginStatus.PRE_SERVER_JOIN;
    }
}
