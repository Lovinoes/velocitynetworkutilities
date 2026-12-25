package de.lovinoes.velocitynetworkchat;

import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.cacheddata.CachedMetaData;
import net.luckperms.api.model.user.User;

import java.util.UUID;
import java.util.function.Function;

/**
 * Prefix, suffix and group for the chat formats, straight from LuckPerms on the proxy. It holds
 * every online player in memory, so asking costs nothing and a change shows in the next message.
 */
public final class Ranks {

    private final boolean installed;
    private final String fallback;

    /** @param fallback shown for a player without one, and for everyone when LuckPerms is missing */
    public Ranks(boolean installed, String fallback) {
        this.installed = installed;
        this.fallback = fallback;
    }

    public String prefix(UUID player) {
        return installed ? LuckPermsRanks.meta(player, CachedMetaData::getPrefix, fallback) : fallback;
    }

    public String suffix(UUID player) {
        return installed ? LuckPermsRanks.meta(player, CachedMetaData::getSuffix, fallback) : fallback;
    }

    public String group(UUID player) {
        return installed ? LuckPermsRanks.meta(player, CachedMetaData::getPrimaryGroup, fallback) : fallback;
    }

    /** A class of its own, so LuckPerms's classes are only looked for when it is installed. */
    private static final class LuckPermsRanks {

        static String meta(UUID player, Function<CachedMetaData, String> value, String fallback) {
            User user = LuckPermsProvider.get().getUserManager().getUser(player);
            String found = user == null ? null : value.apply(user.getCachedData().getMetaData());
            return found == null ? fallback : found;
        }
    }
}
