package de.lovinoes.velocitynetworkutilities;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.config.MessagingType;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.networkutilitiescommon.database.OldDatabase;
import de.lovinoes.networkutilitiescommon.messaging.NetworkMessagingProvider;
import de.lovinoes.networkutilitiescommon.messaging.RedisMessagingProvider;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;
import de.lovinoes.velocitynetworkutilities.util.BackendCommands;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

@Plugin(
        id = "velocitynetworkutilities",
        name = "VelocityNetworkUtilities",
        version = "@version@",
        description = "Shared database and messaging for the network plugins.",
        url = "https://lovinoes.de",
        authors = {"Lovinoes"}
)
public final class VelocityNetworkUtilitiesPlugin {

    private final ProxyServer proxyServer;
    private final Logger logger;
    private final Path dataDirectory;

    private DatabaseManager databaseManager;
    private OldDatabase oldDatabase;
    private NetworkMessagingProvider messagingProvider;
    private boolean started;

    @Inject
    public VelocityNetworkUtilitiesPlugin(ProxyServer proxyServer, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxyServer = proxyServer;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        // Pinned: a new default database is for new installs. Moving an existing one to it by
        // itself would leave every ban, mute and history behind.
        YamlConfig config = YamlConfig.load(dataDirectory, "config.yml", "config.yml",
                getClass().getClassLoader(), Set.of("servers"), Set.of("database", "messaging"));

        moveLegacySqliteFile(config);
        this.databaseManager = new DatabaseManager(config, dataDirectory);
        logger.info("Database pool initialized ({} backend)", databaseManager.type());
        try {
            this.oldDatabase = OldDatabase.open(dataDirectory, getClass().getClassLoader()).orElse(null);
            databaseManager.copyFrom(oldDatabase);
        } catch (RuntimeException e) {
            logger.error("Could not open the database described in {}.", OldDatabase.FILE, e);
        }

        MessagingType messagingType = config.getEnum("messaging.provider", MessagingType.PLUGIN_MESSAGING);
        this.messagingProvider = messagingType == MessagingType.PLUGIN_MESSAGING
                ? new PluginMessagingProvider()
                : new RedisMessagingProvider(config, "messaging.redis");
        this.messagingProvider.start();
        logger.info("Messaging provider active: {}", messagingType);

        new VelocityNetworkAPI(databaseManager, messagingProvider, ServerRules.read(config, proxyServer, logger));
        proxyServer.getEventManager().register(this, new BackendCommands());

        started = true;
        logger.info("VelocityNetworkUtilities core initialized.");
    }

    /**
     * Last of all startup handlers, so every plugin has created its tables and with that copied
     * them. When this plugin did not start, or a move did not work, the proxy stops: every other
     * plugin needs this one, and everybody who was banned could join.
     */
    @Subscribe(priority = Short.MIN_VALUE)
    public void onEverythingInitialized(ProxyInitializeEvent event) {
        // Without oldDatabase the move never began: one of the two databases could not be opened.
        boolean moving = Files.exists(dataDirectory.resolve(OldDatabase.FILE));
        if (moving && (oldDatabase == null || oldDatabase.failed())) {
            logger.error("The move to the new database did not complete, see above. Stopping, because without "
                    + "the old data no ban would be in force. Fix the cause and start again, or delete {} to "
                    + "start with an empty database.", OldDatabase.FILE);
            proxyServer.shutdown();
            return;
        }
        if (!started) {
            logger.error("VelocityNetworkUtilities could not start, see above. Stopping, because without it no ban, "
                    + "mute or vanish would be in force. Fix the cause and start again.");
            proxyServer.shutdown();
            return;
        }
        if (oldDatabase != null) {
            oldDatabase.finish();
            oldDatabase.close();
        }
    }

    /**
     * Last of all shutdown handlers: the other plugins save and unsubscribe in theirs, and need
     * the database and messaging still open while they do.
     */
    @Subscribe(priority = Short.MIN_VALUE)
    public void onProxyShutdown(ProxyShutdownEvent event) {
        try {
            if (messagingProvider != null) {
                messagingProvider.stop();
            }
        } catch (RuntimeException e) {
            logger.warn("The messaging provider did not stop cleanly.", e);
        } finally {
            // Whatever happened above: closing the database is what lets its queued writes finish.
            if (databaseManager != null) {
                databaseManager.close();
            }
        }
        logger.info("VelocityNetworkUtilities shut down cleanly.");
    }

    /**
     * The old default, "plugins/VelocityNetworkUtilities/data.db", was resolved inside this
     * plugin's folder and so ended up nested a folder too deep. The default is now "data.db". A
     * database still at the old place is moved to the configured one before it is opened, so
     * nobody starts over with an empty database. It is never moved over an existing file.
     */
    private void moveLegacySqliteFile(YamlConfig config) {
        if (!"SQLITE".equalsIgnoreCase(config.getString("database.type", "").strip())) {
            return;
        }
        Path target = dataDirectory.resolve(config.getString("database.sqlite.file", "data.db"))
                .toAbsolutePath().normalize();
        Path legacy = dataDirectory.resolve("plugins/VelocityNetworkUtilities/data.db").toAbsolutePath().normalize();
        if (target.equals(legacy) || Files.exists(target) || !Files.exists(legacy)) {
            return;
        }
        try {
            Files.createDirectories(target.getParent());
            // SQLite may keep its journal beside the file; it belongs with the database.
            for (String suffix : new String[] {"", "-wal", "-shm", "-journal"}) {
                Path from = legacy.resolveSibling(legacy.getFileName() + suffix);
                if (Files.exists(from)) {
                    Files.move(from, target.resolveSibling(target.getFileName() + suffix));
                }
            }
            logger.info("Moved the SQLite database from {} to {}.", legacy, target);
        } catch (IOException e) {
            logger.error("Could not move the SQLite database from {} to {}. Move it by hand, or set "
                    + "database.sqlite.file back to plugins/VelocityNetworkUtilities/data.db.", legacy, target, e);
        }
    }
}
