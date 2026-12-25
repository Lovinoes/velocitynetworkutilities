package de.lovinoes.papernetworkvotes;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

/** %networkvotes_...% for PlaceholderAPI. Only touched when that is installed. */
final class VotesExpansion extends PlaceholderExpansion {

    private final Placeholders placeholders;
    private final String version;

    VotesExpansion(Placeholders placeholders, String version) {
        this.placeholders = placeholders;
        this.version = version;
    }

    @Override
    public String getIdentifier() {
        return "networkvotes";
    }

    @Override
    public String getAuthor() {
        return "Lovinoes";
    }

    @Override
    public String getVersion() {
        return version;
    }

    /** Stays through /papi reload, which would otherwise drop it until the next restart. */
    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String name) {
        return placeholders.get(player == null ? null : player.getUniqueId(), name);
    }
}
