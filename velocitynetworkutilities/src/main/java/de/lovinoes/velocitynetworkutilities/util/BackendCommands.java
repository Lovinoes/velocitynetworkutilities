package de.lovinoes.velocitynetworkutilities.util;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.proxy.Player;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;

import java.util.Locale;

/**
 * Hands the commands listed under backend-commands to the server the player is on, although the
 * proxy has one of the same name: "/g" is global chat here, but may be a guild on a minigame.
 */
public final class BackendCommands {

    /**
     * After the mute (200), which has the first word, and before the word filter (150), which then
     * sees that the command leaves the proxy and must not be changed any more.
     */
    @Subscribe(priority = 175)
    public void onCommand(CommandExecuteEvent event) {
        if (!event.getResult().isAllowed() || !(event.getCommandSource() instanceof Player player)) {
            return;
        }
        String root = event.getCommand().strip().split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (VelocityNetworkAPI.get().serverRules().isBackendCommand(player, root)) {
            event.setResult(CommandExecuteEvent.CommandResult.forwardToServer());
        }
    }
}
