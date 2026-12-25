package de.lovinoes.velocitynetworkmoderation.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.networkutilitiescommon.database.DatabaseManager;
import de.lovinoes.playeruuidcachevelocity.PlayerRecord;
import de.lovinoes.velocitynetworkmoderation.Messages;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentDao;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentManager;
import de.lovinoes.velocitynetworkmoderation.punishment.PunishmentType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** /history as a moderator sees it: rendering in every language, and clear and remove end to end. */
public final class HistoryCheck {

    private static int failures = 0;
    private static final long DAY = 86_400_000L;
    private static final HistoryCommand.Words WORDS = new HistoryCommand.Words("clear", "confirm", "remove");
    private static final List<Component> console = new CopyOnWriteArrayList<>();

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);
        long now = 1_800_000_000_000L;

        for (String language : List.of("en-us", "de-de", "de-de-mixed")) {
            System.out.println("== " + language);
            Messages messages = messages(dir, none, language);
            HistoryCommand command = new HistoryCommand(null, null, messages, "x", "y", "z", 25, WORDS);
            Method entryLine = HistoryCommand.class.getDeclaredMethod("entryLine", Punishment.class, long.class);
            entryLine.setAccessible(true);

            List<Punishment> entries = List.of(
                    punishment(1, PunishmentType.BAN, now - DAY, now + 6 * DAY, true, null, 0),
                    punishment(2, PunishmentType.BAN, now - 10 * DAY, Punishment.PERMANENT, false, "Mod", now - 5 * DAY),
                    punishment(3, PunishmentType.MUTE, now - 3 * DAY, now - 2 * DAY, true, null, 0),
                    punishment(4, PunishmentType.IP_BAN, now - DAY, Punishment.PERMANENT, true, null, 0),
                    punishment(5, PunishmentType.KICK, now - DAY, Punishment.PERMANENT, true, null, 0),
                    punishment(6, PunishmentType.WARN, now - DAY, Punishment.PERMANENT, true, null, 0),
                    // Ran out, and the clean-up already marked it inactive: expired, not lifted.
                    punishment(7, PunishmentType.BAN, now - 9 * DAY, now - 8 * DAY, false, null, 0));

            for (Punishment entry : entries) {
                Component line = (Component) entryLine.invoke(command, entry, now);
                String text = plain(line);
                HoverEvent<?> hoverEvent = line.hoverEvent();
                String hover = hoverEvent == null ? "" : plain((Component) hoverEvent.value());
                System.out.println("   " + text + "   |   " + hover.replace("\n", " / "));

                String id = language + " #" + entry.id();
                noRawTags(id + " line", text);
                noRawTags(id + " hover", hover);
                expect(id + " has a hover", hoverEvent != null, true);
                expect(id + " shows its reason", text.contains("Reason " + entry.id()), true);
                boolean revocable = entry.type().isRevocable();
                expect(id + " has a status only if it is a ban or mute", text.split("·").length == (revocable ? 3 : 2),
                        true);
                expect(id + " hover has a length only for bans and mutes",
                        hover.split("\n").length >= (entry.type().isTemporal() ? 6 : 4), true);
                expect(id + " hover says who lifted it only when someone did",
                        hover.contains("Mod"), entry.revokedAt() > 0);
            }
            String expired = plain((Component) entryLine.invoke(command, entries.get(6), now));
            String expiredWord = language.equals("en-us") ? "expired" : "abgelaufen";
            expect(language + " a ban that ran out reads expired, not lifted", expired.endsWith(expiredWord), true);

            Component active = (Component) entryLine.invoke(command, entries.get(0), now);
            expect(language + " the active status is red", colorOf(active, "aktiv", "active"), NamedTextColor.RED);
            expect(language + " the type is coloured", colorOf(active, "Ban", "Bann"), NamedTextColor.RED);
        }

        commandFlow(dir, none);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** Usage, suggestions, the confirm button, clear and remove, against a real SQLite database. */
    private static void commandFlow(Path dir, ClassLoader none) throws Exception {
        System.out.println("== commands");
        Messages messages = messages(dir, none, "en-us");
        Files.deleteIfExists(dir.resolve("history-flow.db"));
        Files.writeString(dir.resolve("db.yml"), "database:\n  type: SQLITE\n  file: history-flow.db\n",
                StandardCharsets.UTF_8);
        YamlConfig dbConfig = YamlConfig.load(dir, "db.yml", none);

        try (DatabaseManager database = new DatabaseManager(dbConfig, dir)) {
            PunishmentDao dao = new PunishmentDao(database, "network_punishments", "network_player_addresses");
            ProxyServer proxy = proxy();
            PunishmentManager manager = new PunishmentManager(proxy, dao, messages, "exempt", System.getLogger("t"));
            HistoryCommand command = new HistoryCommand(proxy, manager, messages, "history", "history.clear",
                    "see", 25, WORDS);

            UUID victim = UUID.randomUUID();
            long now = System.currentTimeMillis();
            Punishment ban = dao.insert(punishmentFor(victim, PunishmentType.BAN, now, Punishment.PERMANENT, true, 0)).join();
            dao.insert(punishmentFor(victim, PunishmentType.WARN, now, Punishment.PERMANENT, true, 0)).join();
            Punishment kick = dao.insert(punishmentFor(victim, PunishmentType.KICK, now, Punishment.PERMANENT, true, 0)).join();
            dao.insert(punishmentFor(victim, PunishmentType.MUTE, now - 3 * DAY, now - DAY, true, 0)).join();
            PlayerRecord record = new PlayerRecord(victim, "Griefer", now, now, now);

            List<Component> modTold = new CopyOnWriteArrayList<>();
            Player mod = player("Mod", Set.of("history", "history.clear"), modTold);
            List<Component> helperTold = new CopyOnWriteArrayList<>();
            Player helper = player("Helper", Set.of("history"), helperTold);

            // Usage: the subcommands only exist for players with the clear permission.
            command.execute(invocation(helper, "history", "Griefer", "clear"));
            expect("without the permission, clear is just wrong usage", plain(last(helperTold)), "» /history <player>");
            command.execute(invocation(mod, "history", "Griefer", "nonsense"));
            expect("with it, the usage lists the subcommands", plain(last(modTold)),
                    "» /history <player> [clear | remove <id>]");
            command.execute(invocation(mod, "history", "Griefer", "remove", "abc"));
            expect("a bad id is wrong usage", plain(last(modTold)), "» /history <player> [clear | remove <id>]");

            // Suggestions.
            expect("the helper gets no subcommands", command.suggestAsync(invocation(helper, "history", "Griefer", "")).get(),
                    List.of());
            expect("the mod does", command.suggestAsync(invocation(mod, "history", "Griefer", "")).get(),
                    List.of("clear", "remove"));
            expect("and confirm after clear", command.suggestAsync(invocation(mod, "history", "Griefer", "clear", "c")).get(),
                    List.of("confirm"));

            // Asking to clear: the count, and a button that runs the confirmation.
            call(command, "askToClear", new Class<?>[] {CommandSource.class, String.class, PlayerRecord.class},
                    mod, "Punishments", record);
            Component ask = waitFor(modTold, 3);
            expect("the question counts what can go", plain(ask),
                    "* Delete 3 entries of \"Griefer\" for good? [Confirm]");
            ClickEvent<?> click = findClick(ask);
            expect("the button runs the confirmation, with the alias used",
                    click, ClickEvent.runCommand("/punishments Griefer clear confirm"));
            expect("nothing was deleted yet", dao.history(victim, 100).join().size(), 4);

            // Remove one.
            call(command, "remove", new Class<?>[] {CommandSource.class, PlayerRecord.class, long.class},
                    mod, record, kick.id());
            expect("removing the kick", plain(waitFor(modTold, 4)), "* Deleted #" + kick.id() + " of \"Griefer\".");
            expect("it is logged to the console", plain(waitForConsole(1)),
                    "* [Security] \"Mod\" deleted history entry #" + kick.id() + " of \"Griefer\".");
            call(command, "remove", new Class<?>[] {CommandSource.class, PlayerRecord.class, long.class},
                    mod, record, ban.id());
            expect("the ban in force is refused", plain(waitFor(modTold, 5)),
                    "* #" + ban.id() + " is still in force. Lift it first.");
            call(command, "remove", new Class<?>[] {CommandSource.class, PlayerRecord.class, long.class},
                    mod, record, 424242L);
            expect("a missing entry", plain(waitFor(modTold, 6)), "* \"Griefer\" has no entry #424242.");

            // Clear.
            call(command, "clear", new Class<?>[] {CommandSource.class, PlayerRecord.class}, mod, record);
            expect("clearing", plain(waitFor(modTold, 7)), "* Deleted 2 entries of \"Griefer\".");
            expect("says what was kept", plain(waitFor(modTold, 8)),
                    "  1 still in force and kept. Lift them first to delete them.");
            expect("and logs it", plain(waitForConsole(2)),
                    "* [Security] \"Mod\" deleted 2 history entries of \"Griefer\".");
            expect("the ban is all that is left", dao.history(victim, 100).join().stream().map(Punishment::id).toList(),
                    List.of(ban.id()));

            call(command, "clear", new Class<?>[] {CommandSource.class, PlayerRecord.class}, mod, record);
            expect("clearing again", plain(waitFor(modTold, 9)), "* \"Griefer\" has nothing that can be deleted.");

            // Renamed words work end to end.
            HistoryCommand german = new HistoryCommand(proxy, manager, messages, "history", "history.clear", "see", 25,
                    new HistoryCommand.Words("leeren", "ja", "entfernen"));
            expect("renamed words are suggested", german.suggestAsync(invocation(mod, "history", "Griefer", "")).get(),
                    List.of("leeren", "entfernen"));
            german.execute(invocation(mod, "history", "Griefer", "clear"));
            expect("and the usage shows them", plain(last(modTold)), "» /history <player> [leeren | entfernen <id>]");
        }
    }

    private static Messages messages(Path dir, ClassLoader none, String language) throws Exception {
        Files.copy(Path.of("velocitynetworkmoderation/src/main/resources/languages/" + language + ".yml"),
                dir.resolve(language + ".yml"), StandardCopyOption.REPLACE_EXISTING);
        return new Messages(YamlConfig.load(dir, language + ".yml", none), "dd.MM.yyyy HH:mm", "permanent", "Console");
    }

    private static void call(HistoryCommand command, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = HistoryCommand.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        method.invoke(command, args);
    }

    private static Component waitFor(List<Component> told, int count) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (told.size() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        return told.size() >= count ? told.get(count - 1) : Component.text("<nothing>");
    }

    private static Component waitForConsole(int count) throws InterruptedException {
        return waitFor(console, count);
    }

    private static Component last(List<Component> told) {
        return told.isEmpty() ? Component.text("<nothing>") : told.get(told.size() - 1);
    }

    private static ClickEvent<?> findClick(Component component) {
        if (component.clickEvent() != null) {
            return component.clickEvent();
        }
        for (Component child : component.children()) {
            ClickEvent<?> found = findClick(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static ProxyServer proxy() {
        ConsoleCommandSource consoleSource = (ConsoleCommandSource) Proxy.newProxyInstance(
                HistoryCheck.class.getClassLoader(), new Class<?>[] {ConsoleCommandSource.class},
                (p, method, arguments) -> {
                    if (method.getName().equals("sendMessage") && arguments != null
                            && arguments[0] instanceof Component c) {
                        console.add(c);
                    }
                    return method.getReturnType() == boolean.class ? true : null;
                });
        return (ProxyServer) Proxy.newProxyInstance(HistoryCheck.class.getClassLoader(), new Class<?>[] {ProxyServer.class},
                (p, method, arguments) -> method.getName().equals("getConsoleCommandSource") ? consoleSource : null);
    }

    private static Player player(String name, Set<String> permissions, List<Component> told) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(HistoryCheck.class.getClassLoader(), new Class<?>[] {Player.class},
                (p, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getUsername" -> name;
                    case "hasPermission" -> permissions.contains((String) arguments[0]);
                    case "sendMessage" -> {
                        if (arguments != null && arguments.length > 0 && arguments[0] instanceof Component c) {
                            told.add(c);
                        }
                        yield null;
                    }
                    default -> {
                        Class<?> type = method.getReturnType();
                        if (type == boolean.class) {
                            yield false;
                        }
                        yield type.isPrimitive() && type != void.class ? 0 : null;
                    }
                });
    }

    private static SimpleCommand.Invocation invocation(CommandSource source, String alias, String... arguments) {
        return (SimpleCommand.Invocation) Proxy.newProxyInstance(HistoryCheck.class.getClassLoader(),
                new Class<?>[] {SimpleCommand.Invocation.class}, (p, method, args) -> switch (method.getName()) {
                    case "source" -> source;
                    case "arguments" -> arguments;
                    case "alias" -> alias;
                    default -> null;
                });
    }

    private static Punishment punishment(long id, PunishmentType type, long created, long expires, boolean active,
                                         String revokedBy, long revokedAt) {
        return new Punishment(id, type, UUID.randomUUID(), "Griefer", "1.2.3.4", null, "Admin",
                "Reason " + id, created, expires, active, revokedBy, revokedAt);
    }

    private static Punishment punishmentFor(UUID victim, PunishmentType type, long created, long expires,
                                            boolean active, long revokedAt) {
        return new Punishment(0, type, victim, "Griefer", "1.2.3.4", null, "Admin", "reason", created, expires,
                active, revokedAt > 0 ? "Mod" : null, revokedAt);
    }

    private static TextColor colorOf(Component component, String... words) {
        List<Component> all = new ArrayList<>();
        collect(component, all, null);
        for (Component node : all) {
            if (node instanceof TextComponent text) {
                for (String word : words) {
                    if (text.content().equals(word)) {
                        return node.color();
                    }
                }
            }
        }
        return null;
    }

    private static void collect(Component component, List<Component> out, TextColor inherited) {
        TextColor color = component.color() != null ? component.color() : inherited;
        out.add(component.color(color));
        for (Component child : component.children()) {
            collect(child, out, color);
        }
    }

    private static void noRawTags(String what, String text) {
        if (text.matches("(?s).*<[a-z_/#][^>]*>.*")) {
            failures++;
            System.out.println(" FAIL " + what + " shows a raw tag: " + text);
        }
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else if (!what.contains(" #")) {
            System.out.println("   ok " + what);
        }
    }

    private HistoryCheck() {
    }
}
