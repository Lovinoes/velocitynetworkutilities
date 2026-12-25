import com.velocitypowered.api.proxy.Player;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.velocitynetworkchat.AntiSpam;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** The chat cooldown and repeat block, against the shipped config and language file, on a fake clock. */
public final class AntiSpamCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/config.yml"), dir.resolve("config.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/languages/en-us.yml"), dir.resolve("en.yml"),
                StandardCopyOption.REPLACE_EXISTING);
        YamlConfig config = YamlConfig.load(dir, "config.yml", none);
        YamlConfig language = YamlConfig.load(dir, "en.yml", none);

        expect("shipped cooldown", config.getLong("anti-spam.cooldown-ms", -1), 1500L);
        expect("shipped repeat window", config.getLong("anti-spam.repeat-window-ms", -1), 10000L);
        expect("shipped bypass", config.getString("anti-spam.bypass-permission", ""),
                "velocitynetworkchat.antispam.bypass");

        AtomicLong now = new AtomicLong(1_000_000);
        AntiSpam spam = new AntiSpam(1500, 10000, true, "velocitynetworkchat.antispam.bypass", language, now::get);
        List<Component> told = new CopyOnWriteArrayList<>();
        Player player = player(Set.of(), told);
        UUID friend = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        expect("the first message is sent", spam.allowChat(player, "GLOBAL", "hello"), true);
        now.addAndGet(500);
        expect("another 0.5s later is not", spam.allowChat(player, "GLOBAL", "something else"), false);
        expect("and the player is told how long to wait", plain(told.get(0)),
                "* Message not sent. Please wait 1s between messages.");
        now.addAndGet(900);
        expect("hammering at 1.4s is still refused", spam.allowChat(player, "GLOBAL", "x"), false);
        now.addAndGet(100);
        expect("at 1.5s after the last sent one it goes through: refusals did not extend it",
                spam.allowChat(player, "GLOBAL", "new words"), true);

        now.addAndGet(2000);
        expect("the same message again is refused", spam.allowChat(player, "GLOBAL", "NEW  words!!"), false);
        expect("as a repeat", plain(told.get(told.size() - 1)), "* Message not sent. You just said that.");
        expect("the same words in another channel are fine", spam.allowChat(player, "LOCAL", "new words"), true);
        now.addAndGet(2000);
        expect("a private message shares the cooldown", spam.allowPrivate(player, friend, "hey"), true);
        now.addAndGet(200);
        expect("so chat right after it is too fast", spam.allowChat(player, "GLOBAL", "hi"), false);
        now.addAndGet(2000);
        expect("\"hey\" to someone else is not a repeat", spam.allowPrivate(player, other, "hey"), true);
        now.addAndGet(2000);
        expect("\"hey\" to the friend again is fine, since the last message went to someone else",
                spam.allowPrivate(player, friend, "hey"), true);
        now.addAndGet(2000);
        expect("but only right after: the last message was to the friend, so again is a repeat",
                spam.allowPrivate(player, friend, "hey"), false);
        now.addAndGet(10_000);
        expect("after the repeat window it may be said again", spam.allowPrivate(player, friend, "hey"), true);

        now.addAndGet(5_000);
        expect("punctuation-only messages are compared as typed", spam.allowChat(player, "GLOBAL", "???"), true);
        now.addAndGet(2_000);
        expect("so !!! is not a repeat of ???", spam.allowChat(player, "GLOBAL", "!!!"), true);

        List<Component> staffTold = new CopyOnWriteArrayList<>();
        Player staff = player(Set.of("velocitynetworkchat.antispam.bypass"), staffTold);
        boolean all = true;
        for (int i = 0; i < 5; i++) {
            all &= spam.allowChat(staff, "GLOBAL", "same");
        }
        expect("the bypass permission is never held back", all, true);
        expect("and never told anything", staffTold.isEmpty(), true);

        AntiSpam noPrivate = new AntiSpam(1500, 10000, false, "", language, now::get);
        noPrivate.allowChat(player, "GLOBAL", "a");
        expect("with private-messages off, /msg right after chat is fine", noPrivate.allowPrivate(player, friend, "b"),
                true);
        expect("an empty bypass permission lets nobody around it",
                noPrivate.allowChat(staff, "GLOBAL", "a") && !noPrivate.allowChat(staff, "GLOBAL", "b"), true);

        AntiSpam off = new AntiSpam(0, 0, true, "", language, now::get);
        expect("0 and 0 turn it off", off.allowChat(player, "GLOBAL", "a") && off.allowChat(player, "GLOBAL", "a"), true);

        // Two threads racing for the same player: exactly one message may win.
        for (int round = 0; round < 200; round++) {
            AntiSpam race = new AntiSpam(1500, 0, true, "", language, now::get);
            Player racer = player(Set.of(), new CopyOnWriteArrayList<>());
            AtomicInteger allowed = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            Thread[] threads = new Thread[8];
            for (int t = 0; t < threads.length; t++) {
                int n = t;
                threads[t] = new Thread(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (race.allowChat(racer, "GLOBAL", "msg " + n)) {
                        allowed.incrementAndGet();
                    }
                });
                threads[t].start();
            }
            start.countDown();
            for (Thread thread : threads) {
                thread.join();
            }
            if (allowed.get() != 1) {
                expect("eight simultaneous messages let exactly one through (round " + round + ")", allowed.get(), 1);
                break;
            }
        }
        System.out.println("   ok eight simultaneous messages let exactly one through, 200 rounds");

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static Player player(Set<String> permissions, List<Component> told) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(AntiSpamCheck.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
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

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private AntiSpamCheck() {
    }
}
