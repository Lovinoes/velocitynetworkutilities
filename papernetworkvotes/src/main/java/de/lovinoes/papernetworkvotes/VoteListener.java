package de.lovinoes.papernetworkvotes;

import de.lovinoes.papernetworkvotes.Protocol.Reward;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;

/** Pays what the proxy asks for, once, and keeps the numbers it sends for the placeholders. */
public final class VoteListener implements PluginMessageListener {

    private final Plugin plugin;
    private final Placeholders placeholders;

    /**
     * The highest reward number a player has been paid. Numbers only rise and arrive in order, so
     * anything up to it was paid before and is only confirmed again.
     *
     * Kept on the player, so it is saved together with what the reward put in their inventory.
     *
     * shortcut: each server knows only what it paid itself, upgrade to a shared table if a
     * confirmation is ever lost right as somebody changes servers, which pays them twice.
     */
    private final NamespacedKey lastPaid;

    public VoteListener(Plugin plugin, Placeholders placeholders) {
        this.plugin = plugin;
        this.placeholders = placeholders;
        this.lastPaid = new NamespacedKey("papernetworkvotes", "last_paid");
    }

    @Override
    public void onPluginMessageReceived(String channel, Player carrier, byte[] message) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            byte type = in.readByte();
            switch (type) {
                case Protocol.REWARD -> {
                    Reward reward = Protocol.readReward(in);
                    UUID player = carrier.getUniqueId();
                    // Commands are main-thread only; plugin messages arrive on a netty thread.
                    Bukkit.getScheduler().runTask(plugin, () -> pay(player, reward));
                }
                case Protocol.STATE -> {
                    // On the main thread too: until it is done with a join, that player is not online yet.
                    Protocol.State state = Protocol.readState(in);
                    Bukkit.getScheduler().runTask(plugin, () -> placeholders.update(state));
                }
                default -> plugin.getLogger().warning("Ignoring a message of unknown type " + type
                        + ". Are PaperNetworkVotes and VelocityNetworkVotes the same version?");
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Ignoring a malformed message from the proxy: " + e.getMessage());
        }
    }

    private void pay(UUID id, Reward reward) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) {
            // Gone in between. It is not confirmed, so the proxy sends it again.
            return;
        }
        long paid = player.getPersistentDataContainer().getOrDefault(lastPaid, PersistentDataType.LONG, 0L);
        if (reward.id() > paid) {
            List<String> commands = switch (reward.kind()) {
                case "VOTE" -> plugin.getConfig().getStringList("rewards.vote");
                case "PARTY" -> plugin.getConfig().getStringList("rewards.party");
                case "STREAK" -> plugin.getConfig().getStringList("rewards.streaks." + reward.amount());
                default -> null;
            };
            if (commands == null) {
                plugin.getLogger().warning("Unknown reward '" + reward.kind() + "'. Update PaperNetworkVotes.");
                return;
            }
            // Before the commands: if one fails, repeating those that worked would be worse.
            player.getPersistentDataContainer().set(lastPaid, PersistentDataType.LONG, reward.id());
            for (String command : commands) {
                run(command.replace("<player>", player.getName()).replace("<uuid>", id.toString())
                        .replace("<streak>", String.valueOf(reward.amount())));
            }
        }
        try {
            player.sendPluginMessage(plugin, Protocol.CHANNEL, Protocol.paid(reward.id()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void run(String command) {
        try {
            if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command)) {
                plugin.getLogger().warning("Vote reward: there is no command '" + command + "'.");
            }
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Vote reward: '" + command + "' failed.", e);
        }
    }
}
