package de.lovinoes.playeruuidcachevelocity;

import de.lovinoes.networkutilitiescommon.database.DatabaseManager;

import java.util.concurrent.Executors;

/** Lets checks in other packages fill the player cache, which only the plugin itself can create. */
public final class TestPlayers {

    public static PlayerCacheAPI open(DatabaseManager database) {
        return new PlayerCacheAPI(new PlayerCacheDao(database, "uuid_cache"),
                new MojangLookupService(Executors.newVirtualThreadPerTaskExecutor(), 5000));
    }

    private TestPlayers() {
    }
}
