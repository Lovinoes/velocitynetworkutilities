package de.lovinoes.velocitynetworkutilities.util;

import com.velocitypowered.api.proxy.ProxyServer;
import org.slf4j.Logger;

/** Says plainly what is missing when chat cannot be stopped without kicking whoever wrote it. */
public final class SignedChat {

    private SignedChat() {
    }

    public static void requireSignedVelocity(ProxyServer proxyServer, Logger logger) {
        if (!proxyServer.getPluginManager().isLoaded("signedvelocity")) {
            logger.error("SignedVelocity is not installed on this proxy. Players will be KICKED when they write in "
                    + "chat, because without it a signed message cannot be stopped or changed. Install it here and on "
                    + "every backend server: https://modrinth.com/plugin/signedvelocity");
        }
    }
}
