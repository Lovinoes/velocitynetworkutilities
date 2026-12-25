import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent.LoginStatus;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.playeruuidcachevelocity.MojangLookupService;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheAPI;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheDao;
import de.lovinoes.playeruuidcachevelocity.listener.PlayerConnectionListener;
import de.lovinoes.velocitynetworkchat.AntiSpam;
import de.lovinoes.velocitynetworkchat.ChannelManager;
import de.lovinoes.velocitynetworkchat.PrivateMessageManager;
import de.lovinoes.velocitynetworkchat.SenderQueue;
import de.lovinoes.velocitynetworkchat.VaultDataCache;
import de.lovinoes.velocitynetworkchat.listener.SessionCleanupListener;
import de.lovinoes.velocitynetworkchat.showcase.ShowcaseService;
import de.lovinoes.velocitynetworkmoderation.Messages;
import de.lovinoes.velocitynetworkmoderation.listener.ConnectionListener;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentManager;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;
import de.lovinoes.velocitynetworkplayerinfo.listener.JoinLeaveListener;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;
import de.lovinoes.velocitynetworkutilities.util.Sessions;

import java.lang.reflect.Constructor;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * A second login of an account that is already online is turned away by the proxy, which still
 * fires DisconnectEvent for it with the same UUID. Nothing kept for the player who is still
 * there may be dropped by that.
 */
public final class SessionCheck {

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);

        helper();

        Files.deleteIfExists(dir.resolve("session.db"));
        Files.writeString(dir.resolve("db.yml"), "database:\n  type: SQLITE\n  sqlite:\n    file: session.db\n",
                StandardCharsets.UTF_8);
        try (DatabaseManager database = new DatabaseManager(YamlConfig.load(dir, "db.yml", none), dir)) {
            new VelocityNetworkAPI(database, new PluginMessagingProvider(), null);
            mute(dir, none, database);
            lastSeen(database);
        }
        joinAndLeave();
        chatState(dir, none);

        Fakes.finish();
    }

    private static void helper() {
        System.out.println("== Sessions");
        Fakes fakes = new Fakes();
        Fakes.Connection steve = fakes.join("Steve", "1.1.1.1");
        Fakes.Connection second = Fakes.duplicateOf(steve);

        Fakes.expect("a second connection going away is not the player leaving",
                Sessions.ended(fakes.proxy, new DisconnectEvent(second.player, LoginStatus.CONFLICTING_LOGIN)), false);
        Fakes.expect("whatever status the proxy gives it",
                Sessions.ended(fakes.proxy, new DisconnectEvent(second.player, LoginStatus.PRE_SERVER_JOIN)), false);
        Fakes.expect("the player's own connection, still listed, is them leaving",
                Sessions.ended(fakes.proxy, new DisconnectEvent(steve.player, LoginStatus.SUCCESSFUL_LOGIN)), true);
        fakes.online.remove(steve.id);
        Fakes.expect("and so is it once the proxy has taken them off the list",
                Sessions.ended(fakes.proxy, new DisconnectEvent(steve.player, LoginStatus.SUCCESSFUL_LOGIN)), true);

        // kick-existing-players: the newer connection takes the place, the older one goes.
        fakes.online.put(steve.id, second.player);
        Fakes.expect("replaced by a newer connection: the account is still on",
                Sessions.ended(fakes.proxy, new DisconnectEvent(steve.player, LoginStatus.CONFLICTING_LOGIN)), false);

        for (LoginStatus status : LoginStatus.values()) {
            boolean wanted = status == LoginStatus.SUCCESSFUL_LOGIN || status == LoginStatus.PRE_SERVER_JOIN;
            Fakes.expect(status + " counts as having logged in: " + wanted,
                    Sessions.hadLoggedIn(new DisconnectEvent(steve.player, status)), wanted);
        }
    }

    /** The mute bypass: a muted player trying to join a second time must stay muted. */
    private static void mute(Path dir, ClassLoader none, DatabaseManager database) throws Exception {
        System.out.println("== mute");
        Files.copy(Path.of("velocitynetworkmoderation/src/main/resources/languages/en-us.yml"),
                dir.resolve("mod-en.yml"), StandardCopyOption.REPLACE_EXISTING);
        Messages messages = new Messages(YamlConfig.load(dir, "mod-en.yml", none), "dd.MM.yyyy HH:mm", "permanent",
                "Console");
        Fakes fakes = new Fakes();
        PunishmentDao dao = new PunishmentDao(database, "network_punishments", "network_player_addresses");
        PunishmentManager manager = new PunishmentManager(fakes.proxy, dao, messages, "exempt", System.getLogger("t"));
        ConnectionListener listener = new ConnectionListener(fakes.proxy, manager, messages, System.getLogger("t"));

        Fakes.Connection griefer = fakes.join("Griefer", "2.2.2.2");
        manager.punish(PunishmentType.MUTE, griefer.id, griefer.name, griefer.address,
                fakes.proxy.getConsoleCommandSource(), "spam", Punishment.PERMANENT).join();
        Fakes.expect("muted to begin with", manager.muteFor(griefer.id).isPresent(), true);

        Fakes.Connection second = Fakes.duplicateOf(griefer);
        listener.onDisconnect(new DisconnectEvent(second.player, LoginStatus.CONFLICTING_LOGIN));
        Fakes.expect("still muted after a second login was turned away", manager.muteFor(griefer.id).isPresent(), true);
        listener.onDisconnect(new DisconnectEvent(second.player, LoginStatus.PRE_SERVER_JOIN));
        Fakes.expect("whatever status it came with", manager.muteFor(griefer.id).isPresent(), true);

        // kick-existing-players: the old connection is dropped after the new one took over.
        fakes.online.put(griefer.id, second.player);
        listener.onDisconnect(new DisconnectEvent(griefer.player, LoginStatus.CONFLICTING_LOGIN));
        Fakes.expect("still muted when a newer login replaced the older one",
                manager.muteFor(griefer.id).isPresent(), true);

        fakes.online.remove(griefer.id);
        listener.onDisconnect(new DisconnectEvent(second.player, LoginStatus.SUCCESSFUL_LOGIN));
        Fakes.expect("forgotten once they really leave, so nothing piles up", manager.muteFor(griefer.id).isPresent(),
                false);
        Fakes.expect("and still in the database for next time",
                dao.findAllInForce(PunishmentType.MUTE, griefer.id, System.currentTimeMillis()).join().size(), 1);
    }

    /** Last seen: only a session that really ended sets it. */
    private static void lastSeen(DatabaseManager database) throws Exception {
        System.out.println("== last seen");
        PlayerCacheDao dao = new PlayerCacheDao(database, "uuid_cache");
        Constructor<PlayerCacheAPI> constructor =
                PlayerCacheAPI.class.getDeclaredConstructor(PlayerCacheDao.class, MojangLookupService.class);
        constructor.setAccessible(true);
        constructor.newInstance(dao, new MojangLookupService(Runnable::run, 1000));

        Fakes fakes = new Fakes();
        PlayerConnectionListener listener = new PlayerConnectionListener(fakes.proxy);
        Fakes.Connection alex = fakes.join("Alex", "3.3.3.3");
        listener.onPostLogin(new PostLoginEvent(alex.player));
        Fakes.waitUntil(() -> dao.findByUuid(alex.id).join().isPresent());

        listener.onDisconnect(new DisconnectEvent(Fakes.duplicateOf(alex).player, LoginStatus.CONFLICTING_LOGIN));
        Thread.sleep(300);
        Fakes.expect("a second login turned away does not count as leaving",
                dao.findByUuid(alex.id).join().orElseThrow().lastLogout(), 0L);

        // Someone refused at login, a banned player for one: known from before, never got in now.
        Fakes.Connection banned = new Fakes.Connection(java.util.UUID.randomUUID(), "Banned", "4.4.4.4", java.util.Set.of());
        dao.recordLogin(banned.id, banned.name, 1000L).join();
        for (LoginStatus status : List.of(LoginStatus.CANCELLED_BY_PROXY, LoginStatus.CANCELLED_BY_USER,
                LoginStatus.CANCELLED_BY_USER_BEFORE_COMPLETE)) {
            listener.onDisconnect(new DisconnectEvent(banned.player, status));
        }
        Thread.sleep(300);
        Fakes.expect("being refused at login does not count as having been seen",
                dao.findByUuid(banned.id).join().orElseThrow().lastLogout(), 0L);

        fakes.online.remove(alex.id);
        listener.onDisconnect(new DisconnectEvent(alex.player, LoginStatus.SUCCESSFUL_LOGIN));
        Fakes.waitUntil(() -> dao.findByUuid(alex.id).join().orElseThrow().lastLogout() > 0);
        Fakes.expect("really leaving is recorded", dao.findByUuid(alex.id).join().orElseThrow().lastLogout() > 0, true);

        // Left before reaching any server: logged in, so the session and its end are real.
        Fakes.Connection early = fakes.join("Early", "5.5.5.5");
        listener.onPostLogin(new PostLoginEvent(early.player));
        Fakes.waitUntil(() -> dao.findByUuid(early.id).join().isPresent());
        fakes.online.remove(early.id);
        listener.onDisconnect(new DisconnectEvent(early.player, LoginStatus.PRE_SERVER_JOIN));
        Fakes.waitUntil(() -> dao.findByUuid(early.id).join().orElseThrow().lastLogout() > 0);
        Fakes.expect("leaving before reaching a server is recorded too",
                dao.findByUuid(early.id).join().orElseThrow().lastLogout() > 0, true);
    }

    /** The leave message: once, when they leave, and not for a connection that was turned away. */
    private static void joinAndLeave() {
        System.out.println("== join and leave");
        Fakes fakes = new Fakes();
        JoinLeaveListener listener = new JoinLeaveListener(fakes.proxy, "<player> joined", "<player> left", "see");
        Fakes.Connection watcher = fakes.join("Watcher", "6.6.6.6");
        Fakes.Connection steve = fakes.join("Steve", "7.7.7.7");

        listener.onServerPostConnect(new ServerPostConnectEvent(steve.player, null));
        Fakes.expect("the join is announced", watcher.toldPlain(), List.of("Steve joined"));

        listener.onDisconnect(new DisconnectEvent(Fakes.duplicateOf(steve).player, LoginStatus.CONFLICTING_LOGIN));
        Fakes.expect("a second login turned away announces no leave", watcher.toldPlain(), List.of("Steve joined"));

        fakes.online.remove(steve.id);
        listener.onDisconnect(new DisconnectEvent(steve.player, LoginStatus.SUCCESSFUL_LOGIN));
        Fakes.expect("the real leave is announced", watcher.toldPlain(), List.of("Steve joined", "Steve left"));

        listener.onDisconnect(new DisconnectEvent(steve.player, LoginStatus.SUCCESSFUL_LOGIN));
        Fakes.expect("and only once", watcher.toldPlain().size(), 2);

        // Never reached a server: no join was announced, so no leave is either.
        Fakes.Connection ghost = fakes.join("Ghost", "8.8.8.8");
        fakes.online.remove(ghost.id);
        listener.onDisconnect(new DisconnectEvent(ghost.player, LoginStatus.PRE_SERVER_JOIN));
        Fakes.expect("nobody who never arrived is said to have left", watcher.toldPlain().size(), 2);
    }

    /** Chat: the channel a player switched to survives a second login being turned away. */
    private static void chatState(Path dir, ClassLoader none) throws Exception {
        System.out.println("== chat state");
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/config.yml"), dir.resolve("chat.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/languages/en-us.yml"), dir.resolve("chat-en.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        YamlConfig config = YamlConfig.load(dir, "chat.yml", none);
        YamlConfig language = YamlConfig.load(dir, "chat-en.yml", none);

        Fakes fakes = new Fakes();
        ChannelManager channels = new ChannelManager(config, language);
        SenderQueue queue = new SenderQueue();
        AntiSpam antiSpam = new AntiSpam(60_000, 0, true, "", language, System::currentTimeMillis);
        ShowcaseService showcase = new ShowcaseService(null, null, language, false, 0, "", 1, List.of());
        PrivateMessageManager messages = new PrivateMessageManager(fakes.proxy, "see", "color", "", "", "", "",
                null, showcase, queue, antiSpam);
        SessionCleanupListener listener = new SessionCleanupListener(fakes.proxy, channels, messages, showcase, queue,
                antiSpam, new VaultDataCache(null, ""));

        Fakes.Connection mod = fakes.join("Mod", "9.9.9.9");
        channels.setActiveChannel(mod.id, "STAFF");
        Fakes.expect("the first message starts the cooldown", antiSpam.allowChat(mod.player, "STAFF", "hello"), true);

        listener.onDisconnect(new DisconnectEvent(Fakes.duplicateOf(mod).player, LoginStatus.CONFLICTING_LOGIN));
        Fakes.expect("still in the channel they switched to", channels.activeChannel(mod.id).key(), "STAFF");
        Fakes.expect("still on their cooldown", antiSpam.allowChat(mod.player, "STAFF", "again"), false);

        fakes.online.remove(mod.id);
        listener.onDisconnect(new DisconnectEvent(mod.player, LoginStatus.SUCCESSFUL_LOGIN));
        Fakes.expect("back to the default once they really left", channels.activeChannel(mod.id).key(), "GLOBAL");
        Fakes.expect("and the cooldown is forgotten", antiSpam.allowChat(mod.player, "GLOBAL", "back"), true);
    }

    private SessionCheck() {
    }
}
