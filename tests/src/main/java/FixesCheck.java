import checks.TestDatabase;
import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import de.lovinoes.networkutilitiescommon.chat.ChatSettingsDao;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.networkutilitiescommon.sound.ConfiguredSound;
import de.lovinoes.networkutilitiescommon.vanish.NetworkVanishDao;
import de.lovinoes.playeruuidcachevelocity.MojangLookupService;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheAPI;
import de.lovinoes.playeruuidcachevelocity.PlayerCacheDao;
import de.lovinoes.velocitynetworkchat.AntiSpam;
import de.lovinoes.velocitynetworkchat.ChannelManager;
import de.lovinoes.velocitynetworkchat.ChatChannel;
import de.lovinoes.velocitynetworkchat.PrivateMessageManager;
import de.lovinoes.velocitynetworkchat.SenderQueue;
import de.lovinoes.velocitynetworkchat.command.ReplyCommand;
import de.lovinoes.velocitynetworkchat.showcase.ShowcaseService;
import de.lovinoes.velocitynetworkmoderation.VelocityNetworkModerationPlugin;
import de.lovinoes.velocitynetworkmoderation.Messages;
import de.lovinoes.velocitynetworkmoderation.command.PunishCommand;
import de.lovinoes.velocitynetworkmoderation.filter.WordFilter;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentManager;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;
import de.lovinoes.velocitynetworkutilities.api.ServerRules;
import de.lovinoes.velocitynetworkutilities.api.VelocityNetworkAPI;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** The smaller fixes of the second review, one section each. */
public final class FixesCheck {

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);

        sounds(dir, none);
        rankPrefix();
        brokenConfig(dir, none);
        channels(dir, none);
        filterCategories(dir, none);
        database(dir, none);
        reply(dir, none);

        // One connection, so that the order of the writes below is certain.
        try (DatabaseManager database = TestDatabase.open(dir, 1)) {
            new VelocityNetworkAPI(database, new PluginMessagingProvider(), ServerRules.NONE);
            storedState(database);
            moderation(dir, none, database);
        }

        Fakes.finish();
    }

    /** A sound key the game would never accept must cost the sound, not the plugin. */
    private static void sounds(Path dir, ClassLoader none) throws Exception {
        System.out.println("== sounds");
        Files.writeString(dir.resolve("sound.yml"), """
                good:
                  key: "minecraft:block.note_block.pling"
                capital:
                  key: "Minecraft:Block.Pling"
                space:
                  key: "minecraft:block pling"
                source:
                  key: "minecraft:block.note_block.pling"
                  source: LOUD
                silenced:
                  enabled: false
                  key: "minecraft:block.note_block.pling"
                """);
        YamlConfig config = YamlConfig.load(dir, "sound.yml", none);
        Fakes.expect("a valid sound loads", sound(config, "good") != null, true);
        Fakes.expect("a key with capitals gives no sound instead of throwing", sound(config, "capital"), "none");
        Fakes.expect("a key with a space gives no sound instead of throwing", sound(config, "space"), "none");
        Fakes.expect("an unknown source gives no sound instead of throwing", sound(config, "source"), "none");
        Fakes.expect("a sound switched off gives none", sound(config, "silenced"), "none");
    }

    private static Object sound(YamlConfig config, String path) {
        try {
            Object sound = ConfiguredSound.fromConfig(config, path, "minecraft:ui.button.click", "MASTER", 1, 1);
            return sound == null ? "none" : sound;
        } catch (RuntimeException e) {
            return "threw " + e;
        }
    }

    /** A rank prefix keeps how it looks and loses what it does. */
    private static void rankPrefix() {
        System.out.println("== rank prefix");
        String prefix = "<click:run_command:'/op Evil'><hover:show_text:'<red>Owner'><gradient:red:gold>[Owner]</gradient></hover></click> ";
        String shown = json(ChatColorParser.parseDisplayOnly(prefix));
        Fakes.expect("no click survives", shown.contains("run_command") || shown.contains("/op Evil")
                || shown.contains("click_event") || shown.contains("clickEvent"), false);
        Fakes.expect("the hover text survives", shown.contains("Owner") && shown.contains("show_text"), true);
        Fakes.expect("the text is all there", Fakes.plain(ChatColorParser.parseDisplayOnly(prefix)).contains("[Owner] "), true);
        Fakes.expect("the colours are there", shown.contains("color"), true);

        for (String tag : List.of("<click:open_url:'https://example.com'>x</click>",
                "<click:suggest_command:'/pay Evil 1000'>x</click>", "<insert:gotcha>x</insert>",
                "<click:copy_to_clipboard:secret>x</click>")) {
            String rendered = json(ChatColorParser.parseDisplayOnly(tag));
            Fakes.expect("nothing that acts in " + tag, rendered.contains("example.com") && rendered.contains("open_url")
                    || rendered.contains("suggest_command") || rendered.contains("insertion")
                    || rendered.contains("copy_to_clipboard"), false);
        }

        Component legacy = ChatColorParser.parseDisplayOnly("&c[Admin]");
        Fakes.expect("legacy colour codes still work", Fakes.plain(legacy), "[Admin]");
        Fakes.expect("and colour it", json(legacy).contains("red"), true);
        Fakes.expect("a font is kept", json(ChatColorParser.parseDisplayOnly("<font:myserver:icons>A</font>"))
                .contains("myserver:icons"), true);
        // The trusted parser, used when the operator allows clicks, is unchanged.
        Fakes.expect("with clicks allowed the click is kept", json(ChatColorParser.parse(prefix)).contains("/op Evil"), true);
        Fakes.expect("an empty prefix is empty", ChatColorParser.parseDisplayOnly(""), Component.empty());
        Fakes.expect("player input still gets no hover at all",
                ChatColorParser.parseUntrusted("<hover:show_text:'x'>y</hover>").hoverEvent() == null, true);
        Fakes.expect("named colours unaffected", ChatColorParser.parseDisplayOnly("<red>x").color(), NamedTextColor.RED);
    }

    private static String json(Component component) {
        return GsonComponentSerializer.gson().serialize(component);
    }

    /** A config whose top level is not options says so in words. */
    private static void brokenConfig(Path dir, ClassLoader none) throws Exception {
        System.out.println("== broken config");
        Files.writeString(dir.resolve("list.yml"), "- one\n- two\n");
        String message;
        try {
            YamlConfig.load(dir, "list.yml", none);
            message = "<loaded>";
        } catch (IllegalStateException e) {
            message = e.getMessage();
        } catch (RuntimeException e) {
            message = "wrong exception: " + e;
        }
        Fakes.expect("a list at the top is reported by file name", message.startsWith("list.yml has to be"), true);

        Files.writeString(dir.resolve("empty.yml"), "# nothing but a comment\n");
        Fakes.expect("an empty file loads as no options", YamlConfig.load(dir, "empty.yml", none).getString("x", "d"), "d");
    }

    /** Channels are written by hand, so every way of writing one wrongly has to be survivable. */
    private static void channels(Path dir, ClassLoader none) throws Exception {
        System.out.println("== channels");
        Files.writeString(dir.resolve("channels.yml"), """
                default-channel: " global "
                channels:
                  GLOBAL:
                    permission: ""
                    command-triggers: ["G", "/Global", 7, "two words", ""]
                    prefix-trigger: "!"
                    scope: NETWORK
                  BROKEN: just a value
                  ALSO-BROKEN:
                    - a list
                  bare:
                    permission:
                    read-permission:
                    prefix-trigger:
                    scope:
                  trade:
                    permission: "trade.write"
                  42:
                    permission: "numbered"
                """);
        Files.writeString(dir.resolve("channels-lang.yml"), """
                channels:
                  GLOBAL:
                    display-name: "Global"
                    format: "[G] <player>: <message>"
                  trade:
                    display-name: "Trade"
                    format: "[T] <player>: <message>"
                """);
        ChannelManager manager = new ChannelManager(YamlConfig.load(dir, "channels.yml", none),
                YamlConfig.load(dir, "channels-lang.yml", none));

        Fakes.expect("the channels that are sections load, the rest are skipped",
                List.copyOf(manager.channels().keySet()), List.of("GLOBAL", "BARE", "TRADE", "42"));
        ChatChannel global = manager.byKey("global").orElseThrow();
        Fakes.expect("triggers are text, lower case, without a slash, one word each",
                global.commandTriggers(), List.of("g", "global", "7"));
        Fakes.expect("the default channel is found despite stray spaces and case",
                manager.activeChannel(UUID.randomUUID()).key(), "GLOBAL");

        ChatChannel bare = manager.byKey("BARE").orElseThrow();
        Fakes.expect("an option left empty is no permission, not the word null", bare.permission(), "");
        Fakes.expect("the same for reading", bare.readPermission(), "");
        Fakes.expect("and for the prefix", bare.prefixTrigger(), "");
        Fakes.expect("and an empty scope is the whole network", bare.scope(), ChatChannel.ChannelScope.NETWORK);
        Fakes.expect("a channel with no wording gets a usable format", bare.format(), "<player>: <message>");

        ChatChannel trade = manager.byKey("Trade").orElseThrow();
        Fakes.expect("wording written under the name as typed is found", trade.displayName(), "Trade");
        Fakes.expect("and its format", trade.format(), "[T] <player>: <message>");
        Fakes.expect("reading follows writing when not said otherwise", trade.readPermission(), "trade.write");
        Fakes.expect("a channel named with a number loads", manager.byKey("42").orElseThrow().permission(), "numbered");

        // The shipped file still gives exactly what it always did.
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/config.yml"), dir.resolve("shipped.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/languages/en-us.yml"), dir.resolve("shipped-en.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        ChannelManager shipped = new ChannelManager(YamlConfig.load(dir, "shipped.yml", none),
                YamlConfig.load(dir, "shipped-en.yml", none));
        Fakes.expect("shipped: four channels", List.copyOf(shipped.channels().keySet()),
                List.of("LOCAL", "NEAR", "GLOBAL", "STAFF"));
        ChatChannel staff = shipped.byKey("STAFF").orElseThrow();
        Fakes.expect("shipped: staff is private both ways", staff.readPermission(), "velocitynetworkchat.channel.staff");
        Fakes.expect("shipped: staff triggers", staff.commandTriggers(), List.of("sc", "staffchat"));
        Fakes.expect("shipped: staff prefix", staff.prefixTrigger(), "#");
        Fakes.expect("shipped: global is public to read", shipped.byKey("GLOBAL").orElseThrow().readPermission(), "");
        Fakes.expect("shipped: local range", shipped.byKey("LOCAL").orElseThrow().distance(), 100);
    }

    /** A category named with a number stopped the plugin before it registered /ban and the others. */
    private static void filterCategories(Path dir, ClassLoader none) throws Exception {
        System.out.println("== filter categories");
        Files.writeString(dir.resolve("numbers.yml"), """
                categories:
                  1488:
                    action: block
                    words: [abc]
                """);
        Constructor<?> constructor = VelocityNetworkModerationPlugin.class.getConstructors()[0];
        Method read = VelocityNetworkModerationPlugin.class.getDeclaredMethod("filterCategories", YamlConfig.class);
        read.setAccessible(true);
        Object categories = read.invoke(constructor.newInstance(null, LoggerFactory.getLogger("test"), dir),
                YamlConfig.load(dir, "numbers.yml", none));
        Fakes.expect("a number is a name like any other", categories, List.of(
                new WordFilter.Category("1488", WordFilter.Action.BLOCK, true, List.of("abc"))));
    }

    /** Work handed in after shutdown fails through its future, and odd pool settings do not throw. */
    private static void database(Path dir, ClassLoader none) throws Exception {
        System.out.println("== database");
        Files.deleteIfExists(dir.resolve("closing.db"));
        Files.writeString(dir.resolve("closing.yml"), """
                database:
                  type: SQLITE
                  sqlite:
                    file: closing.db
                  pool:
                    maximum-pool-size: 0
                    connection-timeout-ms: 100
                """);
        DatabaseManager database;
        try {
            database = new DatabaseManager(YamlConfig.load(dir, "closing.yml", none), dir);
        } catch (RuntimeException e) {
            Fakes.expect("a pool size and timeout of zero do not stop it starting", e.toString(), "<started>");
            return;
        }
        Fakes.expect("a pool size and timeout of zero do not stop it starting", "<started>", "<started>");
        Fakes.expect("it works", database.execute(connection -> 7).join(), 7);
        database.close();

        CompletableFuture<Integer> late;
        try {
            late = database.execute(connection -> 1);
        } catch (RuntimeException e) {
            Fakes.expect("work after close is not thrown at the caller", e.toString(), "<a failed future>");
            return;
        }
        Fakes.expect("work after close fails through its future", late.isCompletedExceptionally(), true);
    }

    /** "/r" followed by nothing but spaces is not a message. */
    private static void reply(Path dir, ClassLoader none) throws Exception {
        System.out.println("== reply");
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/languages/en-us.yml"), dir.resolve("reply-en.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        YamlConfig language = YamlConfig.load(dir, "reply-en.yml", none);
        Fakes fakes = new Fakes();
        SenderQueue queue = new SenderQueue();
        AntiSpam antiSpam = new AntiSpam(0, 0, true, "", language, System::currentTimeMillis);
        ShowcaseService showcase = new ShowcaseService(null, null, language, false, 0, "", 1, List.of());
        PrivateMessageManager manager = new PrivateMessageManager(fakes.proxy, "see", "color", "out <message>",
                "in <message>", "nobody", "no reply target", null, showcase, queue, antiSpam);
        ReplyCommand command = new ReplyCommand(manager, "msg", language);
        Fakes.Connection steve = fakes.join("Steve", "1.1.1.1");

        command.execute(Fakes.invocation(steve.player, "r"));
        command.execute(Fakes.invocation(steve.player, "r", ""));
        command.execute(Fakes.invocation(steve.player, "r", "", "", ""));
        Fakes.expect("nothing, an empty word and several empty words all show the usage",
                steve.toldPlain(), List.of("» /r [message]", "» /r [message]", "» /r [message]"));
        command.execute(Fakes.invocation(steve.player, "r", "hello"));
        Fakes.expect("a real message goes on to the reply logic", steve.toldPlain().get(3), "no reply target");
    }

    /** Vanish and the mention sound are stored as they are when the write runs. */
    private static void storedState(DatabaseManager database) throws Exception {
        System.out.println("== stored state");
        NetworkVanishDao vanish = new NetworkVanishDao(database, "network_vanish_state");
        UUID staff = UUID.randomUUID();
        AtomicBoolean vanished = new AtomicBoolean(true);
        // Asked for while true, flipped before it can run: what is stored is the newer state.
        CompletableFuture<Void> gate = new CompletableFuture<>();
        CompletableFuture<Void> started = new CompletableFuture<>();
        CompletableFuture<Void> blocker = database.executeVoid(connection -> {
            started.complete(null);
            gate.join();
        });
        started.join();
        CompletableFuture<Void> write = vanish.setVanished(staff, vanished::get);
        vanished.set(false);
        gate.complete(null);
        blocker.join();
        write.join();
        Fakes.expect("the state at the time of writing is what is stored", vanish.loadVanishedPlayers().join().contains(staff), false);
        vanish.setVanished(staff, true).join();
        Fakes.expect("the plain form still stores what it is given", vanish.loadVanishedPlayers().join(), java.util.Set.of(staff));

        // A row somebody edited by hand must not cost everybody else their vanish.
        database.executeVoid(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO network_vanish_state (uuid, vanished) VALUES ('not-a-uuid', TRUE)");
            } catch (java.sql.SQLException e) {
                throw new RuntimeException(e);
            }
        }).join();
        Fakes.expect("a malformed row is skipped, the rest still load", vanish.loadVanishedPlayers().join(),
                java.util.Set.of(staff));

        ChatSettingsDao settings = new ChatSettingsDao(database, "chat_settings");
        UUID player = UUID.randomUUID();
        settings.setMentionSoundDisabled(player, () -> true).join();
        Fakes.expect("the mention sound is stored off", settings.loadMentionSoundDisabled().join(), java.util.Set.of(player));
        settings.setMentionSoundDisabled(player, false).join();
        Fakes.expect("and on again", settings.loadMentionSoundDisabled().join(), java.util.Set.of());
    }

    /** /kick needs someone to kick, and an IP ban removes everyone on the address. */
    private static void moderation(Path dir, ClassLoader none, DatabaseManager database) throws Exception {
        System.out.println("== moderation");
        Files.copy(Path.of("velocitynetworkmoderation/src/main/resources/languages/en-us.yml"),
                dir.resolve("mod-en.yml"), StandardCopyOption.REPLACE_EXISTING);
        Messages messages = new Messages(YamlConfig.load(dir, "mod-en.yml", none), "dd.MM.yyyy HH:mm", "permanent",
                "Console");
        Fakes fakes = new Fakes();
        PunishmentDao dao = new PunishmentDao(database, "network_punishments", "network_player_addresses");
        PunishmentManager manager = new PunishmentManager(fakes.proxy, dao, messages, "exempt", System.getLogger("t"));

        PlayerCacheDao cache = new PlayerCacheDao(database, "uuid_cache");
        Constructor<PlayerCacheAPI> constructor =
                PlayerCacheAPI.class.getDeclaredConstructor(PlayerCacheDao.class, MojangLookupService.class);
        constructor.setAccessible(true);
        constructor.newInstance(cache, new MojangLookupService(Runnable::run, 1000));

        Fakes.Connection mod = fakes.join("Mod", "10.0.0.1", "kick", "banip");
        Fakes.Connection target = fakes.join("Target", "20.0.0.2");
        Fakes.Connection sibling = fakes.join("Sibling", "20.0.0.2");
        Fakes.Connection staffAtHome = fakes.join("StaffAtHome", "20.0.0.2", "exempt");
        Fakes.Connection bystander = fakes.join("Bystander", "30.0.0.3");
        UUID gone = UUID.randomUUID();
        for (Fakes.Connection known : List.of(target, sibling, staffAtHome, bystander)) {
            cache.recordLogin(known.id, known.name, 1000L).join();
        }
        cache.recordLogin(gone, "Gone", 1000L).join();

        PunishCommand kick = command(fakes, manager, messages, PunishmentType.KICK, "kick");
        kick.execute(Fakes.invocation(mod.player, "kick", "Gone", "bye"));
        Fakes.waitUntil(() -> !mod.told.isEmpty());
        Fakes.expect("kicking someone who is not connected says so", mod.toldPlain(), List.of("* \"Gone\" is not online."));
        Thread.sleep(200);
        Fakes.expect("and records nothing", dao.history(gone, 10).join().size(), 0);
        Fakes.expect("and announces nothing", bystander.told.size(), 0);

        kick.execute(Fakes.invocation(mod.player, "kick", "Bystander", "bye"));
        Fakes.waitUntil(() -> !bystander.disconnectedWith.isEmpty());
        Fakes.expect("kicking someone who is connected disconnects them", bystander.disconnectedWith.size(), 1);
        Fakes.expect("with the reason on the screen", Fakes.plain(bystander.disconnectedWith.get(0)).contains("bye"), true);
        Fakes.expect("and records it", dao.history(bystander.id, 10).join().get(0).type(), PunishmentType.KICK);

        PunishCommand banIp = command(fakes, manager, messages, PunishmentType.IP_BAN, "banip");
        banIp.execute(Fakes.invocation(mod.player, "banip", "Target", "alts"));
        Fakes.waitUntil(() -> !target.disconnectedWith.isEmpty() && !sibling.disconnectedWith.isEmpty());
        Thread.sleep(200);
        Fakes.expect("an IP ban disconnects the player it was placed through", target.disconnectedWith.size(), 1);
        Fakes.expect("and everyone else on that address", sibling.disconnectedWith.size(), 1);
        Fakes.expect("with the IP ban screen", Fakes.plain(sibling.disconnectedWith.get(0)).contains("Your IP has been banned"), true);
        Fakes.expect("but not someone who cannot be punished", staffAtHome.disconnectedWith.size(), 0);
        Fakes.expect("and nobody on another address", mod.disconnectedWith.size(), 0);

        // An ordinary ban still removes only its own player.
        Fakes.Connection one = fakes.join("One", "40.0.0.4");
        Fakes.Connection other = fakes.join("Other", "40.0.0.4");
        Punishment ban = new Punishment(1, PunishmentType.BAN, one.id, one.name, one.address, null, "Mod", "x",
                0, Punishment.PERMANENT, true, null, 0);
        manager.enforceBan(ban, Component.text("banned"));
        Fakes.expect("a ban disconnects its player", one.disconnectedWith.size(), 1);
        Fakes.expect("and nobody who merely shares the address", other.disconnectedWith.size(), 0);

        // An IP ban on a bare address, with no player attached.
        Punishment bare = new Punishment(2, PunishmentType.IP_BAN, null, null, "40.0.0.4", null, "Mod", "x",
                0, Punishment.PERMANENT, true, null, 0);
        manager.enforceBan(bare, Component.text("ip banned"));
        Fakes.expect("an IP ban on a bare address removes who is on it", other.disconnectedWith.size(), 1);

        // The index statement: created once, and the table set up again without complaint.
        new PunishmentDao(database, "network_punishments", "network_player_addresses");
        long indexes = database.execute((Connection connection) -> {
            java.util.Set<String> names = new java.util.HashSet<>();
            try (ResultSet found = connection.getMetaData().getIndexInfo(connection.getCatalog(), null,
                    "network_punishments", false, false)) {
                while (found.next()) {
                    names.add(String.valueOf(found.getString("INDEX_NAME")));
                }
            } catch (java.sql.SQLException e) {
                throw new RuntimeException(e);
            }
            return names.stream().filter(name -> name.startsWith("idx_")).count();
        }).join();
        Fakes.expect("both indexes exist after setting up twice", indexes, 2L);
    }

    private static PunishCommand command(Fakes fakes, PunishmentManager manager, Messages messages,
                                         PunishmentType type, String key) {
        return new PunishCommand(fakes.proxy, manager, messages, type, key, key, "see", "", "-s", "seesilent",
                List.of(), Punishment.PERMANENT, 255);
    }

    private FixesCheck() {
    }
}
