package de.lovinoes.papernetworkvotes;

import org.bukkit.plugin.java.JavaPlugin;

public final class PaperNetworkVotesPlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Placeholders placeholders = new Placeholders();
        getServer().getMessenger().registerIncomingPluginChannel(this, Protocol.CHANNEL, new VoteListener(this, placeholders));
        getServer().getMessenger().registerOutgoingPluginChannel(this, Protocol.CHANNEL);

        boolean placeholderApi = getServer().getPluginManager().isPluginEnabled("PlaceholderAPI");
        if (placeholderApi) {
            new VotesExpansion(placeholders, getPluginMeta().getVersion()).register();
        }
        getLogger().info("PaperNetworkVotes initialized, paying rewards"
                + (placeholderApi ? " and offering %networkvotes_...% placeholders." : ". No placeholders without PlaceholderAPI."));
    }

    @Override
    public void onDisable() {
        getServer().getMessenger().unregisterIncomingPluginChannel(this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this);
    }
}
