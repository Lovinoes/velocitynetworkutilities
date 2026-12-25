package de.lovinoes.velocitynetworkchat.showcase;

import com.velocitypowered.api.proxy.Player;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.velocitynetworkchat.backend.Protocol;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** The renderer, the injection guard and token replacement, against the real language files. */
public final class ShowcaseCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        ClassLoader none = new URLClassLoader(new URL[0], null);

        Files.copy(Path.of("velocitynetworkchat/src/main/resources/languages/en-us.yml"),
                dir.resolve("en.yml"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(Path.of("velocitynetworkchat/src/main/resources/config.yml"),
                dir.resolve("config.yml"), StandardCopyOption.REPLACE_EXISTING);
        YamlConfig language = YamlConfig.load(dir, "en.yml", none);
        YamlConfig config = YamlConfig.load(dir, "config.yml", none);

        ShowcaseRenderer renderer = new ShowcaseRenderer(language,
                ShowcaseRenderer.click(config, "showcase.item.click"),
                ShowcaseRenderer.click(config, "showcase.inventory.click"),
                ShowcaseRenderer.click(config, "showcase.position.click"),
                config.getInt("showcase.inventory.max-entries", 41));

        injection();
        item(renderer);
        inventory(language, renderer);
        position(renderer);
        replacement(language, renderer, config);
        cooldown(language, renderer, config);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** The reason ComponentSafety exists. */
    private static void injection() {
        System.out.println("== injection");
        Component evil = Component.text("HYAAAA !!!")
                .clickEvent(ClickEvent.runCommand("/op everyone"))
                .hoverEvent(HoverEvent.showText(Component.text("totally safe")))
                .insertion("/op everyone")
                .append(Component.text(" child").clickEvent(ClickEvent.runCommand("/deop admin")))
                .append(Component.translatable("chat.type.text",
                        Component.text("arg").clickEvent(ClickEvent.runCommand("/stop"))));

        String inert = json(ComponentSafety.inert(evil));
        String unstyled = json(ComponentSafety.unstyled(evil));
        for (String json : List.of(inert, unstyled)) {
            for (String bad : List.of("/op", "/deop", "/stop", "totally safe", "insertion", "click_event", "run_command")) {
                if (json.contains(bad)) {
                    fail("a sanitised component still carries " + bad + ": " + json);
                }
            }
        }
        expect("the text survives", plain(ComponentSafety.inert(evil)).startsWith("HYAAAA !!! child"), true);
        System.out.println("   ok clicks, hovers and insertions are gone at every depth, arguments included");

        Component coloured = Component.text("Red", NamedTextColor.RED)
                .append(Component.translatable("item.minecraft.diamond_sword").color(NamedTextColor.GOLD));
        Component bare = ComponentSafety.unstyled(coloured);
        expect("unstyled drops the root colour", bare.style(), Style.empty());
        expect("unstyled drops a child colour", bare.children().get(0).style(), Style.empty());
        expect("unstyled keeps the text translatable", json(bare).contains("item.minecraft.diamond_sword"), true);
        expect("inert keeps colours", ComponentSafety.inert(coloured).color(), NamedTextColor.RED);

        Component deep = Component.text("0");
        for (int i = 1; i < 5_000; i++) {
            deep = Component.text(String.valueOf(i)).append(deep);
        }
        try {
            ComponentSafety.inert(deep);
            System.out.println("   ok a 5000-deep component is handled without overflowing the stack");
        } catch (StackOverflowError e) {
            fail("a deeply nested name overflowed the stack");
        }

        expect("bad JSON falls back to the plain text",
                plain(ComponentSafety.parse(new Protocol.Line("{not json", "Fallback"))), "Fallback");
        expect("empty JSON falls back to the plain text",
                plain(ComponentSafety.parse(new Protocol.Line("", "Plain"))), "Plain");
    }

    private static void item(ShowcaseRenderer renderer) {
        System.out.println("== item");
        String evilName = json(Component.text("HYAAAA !!!", NamedTextColor.RED)
                .clickEvent(ClickEvent.runCommand("/op everyone")));
        Protocol.Item sword = new Protocol.Item("minecraft:diamond_sword", 1,
                new Protocol.Line(evilName, "HYAAAA !!!"),
                List.of(new Protocol.Line(json(Component.text("Forged in fire")), "Forged in fire")),
                List.of(new Protocol.Line(json(Component.translatable("enchantment.minecraft.sharpness")), "Sharpness")),
                12, 1561, false);

        Component shown = renderer.item("Lovinoes", "lobby", sword);
        expect("the chat text is the bracketed name", plain(shown), "[HYAAAA !!!]");
        expect("the brackets are aqua, as the language file says", shown.color(), NamedTextColor.AQUA);
        if (json(shown).contains("/op")) {
            fail("the item's own click reached the chat line");
        } else {
            System.out.println("   ok the item's own click never reaches the chat line");
        }
        // The name inherits aqua: its own red must not be on the chat text.
        if (json(shown.hoverEvent(null)).contains("red")) {
            fail("the chat text kept the item's own colour: " + json(shown.hoverEvent(null)));
        } else {
            System.out.println("   ok the name takes on the format's colour");
        }

        String hover = hover(shown);
        expect("hover shows the name", hover.contains("HYAAAA !!!"), true);
        expect("hover shows the lore", hover.contains("Forged in fire"), true);
        expect("hover shows the enchantment", hover.contains("enchantment.minecraft.sharpness"), true);
        expect("hover shows durability", hover.contains("Durability: 1549 / 1561"), true);
        expect("hover shows the item id", hover.contains("minecraft:diamond_sword"), true);
        System.out.println("   ok hover:\n      " + hover.replace("\n", "\n      "));

        Protocol.Item stack = new Protocol.Item("minecraft:stone", 16, new Protocol.Line("", "Stone"),
                List.of(), List.of(), 0, 0, false);
        Component many = renderer.item("Lovinoes", "lobby", stack);
        expect("a stack shows its amount", plain(many), "[Stone x16]");
        expect("an undamageable item has no durability line", hover(many).contains("Durability"), false);

        Protocol.Item unbreakable = new Protocol.Item("minecraft:elytra", 1, new Protocol.Line("", "Elytra"),
                List.of(), List.of(), 5, 432, true);
        String unbreakableHover = hover(renderer.item("Lovinoes", "lobby", unbreakable));
        expect("unbreakable wins over durability", unbreakableHover.contains("Unbreakable"), true);
        expect("and durability is not shown too", unbreakableHover.contains("Durability"), false);

        Component empty = renderer.item("Lovinoes", "lobby", null);
        expect("an empty hand says so", plain(empty), "[empty hand]");
        expect("with its own hover", hover(empty).contains("Lovinoes is not holding anything."), true);
    }

    private static void inventory(YamlConfig language, ShowcaseRenderer renderer) {
        System.out.println("== inventory");
        List<Protocol.Entry> entries = List.of(
                entry(Protocol.OFFHAND, "Shield", 1),
                entry(Protocol.ARMOR, "Iron Helmet", 1),
                entry(Protocol.HOTBAR, "Diamond Sword", 1),
                entry(Protocol.STORAGE, "Cobblestone", 64),
                entry(Protocol.HOTBAR, "Torch", 32));

        Component shown = renderer.inventory("Lovinoes", "lobby", entries);
        expect("the chat text", plain(shown), "[Lovinoes's inventory]");
        String hover = hover(shown);
        int hotbar = hover.indexOf("Hotbar");
        int storage = hover.indexOf("Inventory\n");
        int armor = hover.indexOf("Armor");
        int offhand = hover.indexOf("Off hand");
        if (!(hotbar >= 0 && hotbar < storage && storage < armor && armor < offhand)) {
            fail("sections are not in hotbar, inventory, armor, off hand order:\n" + hover);
        } else {
            System.out.println("   ok sections in order:\n      " + hover.replace("\n", "\n      "));
        }
        expect("an entry shows its amount", hover.contains("Cobblestone x64"), true);

        ShowcaseRenderer capped = new ShowcaseRenderer(language, ShowcaseRenderer.Click.NONE,
                ShowcaseRenderer.Click.NONE, ShowcaseRenderer.Click.NONE, 2);
        String cappedHover = hover(capped.inventory("Lovinoes", "lobby", entries));
        expect("past max-entries the rest is summed up", cappedHover.contains("... and 3 more"), true);
        expect("and only the first entries are listed", cappedHover.contains("Shield"), false);

        String emptyHover = hover(renderer.inventory("Lovinoes", "lobby", List.of()));
        expect("an empty inventory says so", emptyHover.contains("Nothing in it."), true);
        expect("with no section headings", emptyHover.contains("Hotbar"), false);
    }

    private static void position(ShowcaseRenderer renderer) {
        System.out.println("== position");
        Component shown = renderer.position("Lovinoes", "survival",
                new Protocol.Position("world_nether", -120, 64, 33));
        expect("the chat text", plain(shown), "[-120, 64, 33]");
        String hover = hover(shown);
        expect("hover names the server, from the proxy", hover.contains("Server: survival"), true);
        expect("hover names the world", hover.contains("World: world_nether"), true);
        ClickEvent<?> click = shown.clickEvent();
        if (click == null || click.action() != ClickEvent.Action.COPY_TO_CLIPBOARD
                || !json(shown).contains("-120 64 33")) {
            fail("the configured click did not copy the coordinates: " + click);
        } else {
            System.out.println("   ok clicking copies -120 64 33");
        }
    }

    private static void replacement(YamlConfig language, ShowcaseRenderer renderer, YamlConfig config) throws Exception {
        System.out.println("== token replacement");
        ShowcaseService service = new ShowcaseService(null, renderer, language, true, 0, "",
                config.getInt("showcase.max-per-message", 3),
                List.of(
                        new ShowcaseService.Kind(Protocol.ITEM, true, config.getStringList("showcase.item.tokens"), ""),
                        new ShowcaseService.Kind(Protocol.INVENTORY, true, config.getStringList("showcase.inventory.tokens"), "inv.use"),
                        new ShowcaseService.Kind(Protocol.POSITION, true, config.getStringList("showcase.position.tokens"), "")));

        Protocol.Showcase snapshot = new Protocol.Showcase(Protocol.ITEM | Protocol.INVENTORY | Protocol.POSITION,
                new Protocol.Item("minecraft:stick", 1, new Protocol.Line("", "Stick"), List.of(), List.of(), 0, 0, false),
                List.of(entry(Protocol.HOTBAR, "Torch", 3)),
                new Protocol.Position("world", 1, 2, 3));

        Player allowed = player(Set.of("inv.use"));
        Player denied = player(Set.of());

        expect("tokens are matched regardless of case",
                plain(replace(service, allowed, "look [ITEM]", snapshot)), "look [Stick]");
        expect("each kind is replaced",
                plain(replace(service, allowed, "[item] [inv] [pos]", snapshot)),
                "[Stick] [Lovinoes's inventory] [1, 2, 3]");
        expect("aliases work",
                plain(replace(service, allowed, "[i] [inventory] [loc]", snapshot)),
                "[Stick] [Lovinoes's inventory] [1, 2, 3]");
        expect("past max-per-message the rest stay as typed",
                plain(replace(service, allowed, "[pos] [pos] [pos] [pos] [item]", snapshot)),
                "[1, 2, 3] [1, 2, 3] [1, 2, 3] [pos] [item]");
        expect("without the permission a token stays as typed",
                plain(replace(service, denied, "[inv] and [item]", snapshot)), "[inv] and [Stick]");
        expect("with no answer from the backend tokens stay as typed",
                plain(service.replace(allowed, "lobby", Component.text("[item] [pos]"), Optional.empty())),
                "[item] [pos]");
        expect("text around a token is untouched",
                plain(replace(service, allowed, "a[item]b", snapshot)), "a[Stick]b");
        expect("an ordinary word is not a token",
                plain(replace(service, allowed, "item inv pos", snapshot)), "item inv pos");

        expect("only the parts a player may use are requested",
                service.requestedParts(denied, "[item] [inv] [pos]"), Protocol.ITEM | Protocol.POSITION);
        expect("nothing is requested for a message with no token",
                service.requestedParts(allowed, "hello there"), 0);
    }

    private static void cooldown(YamlConfig language, ShowcaseRenderer renderer, YamlConfig config) throws Exception {
        System.out.println("== cooldown");
        // Players here are on no server, so the bridge answers empty at once and tokens stay as
        // typed: what matters is whether the message is sent at all.
        com.velocitypowered.api.proxy.ProxyServer proxy = (com.velocitypowered.api.proxy.ProxyServer)
                Proxy.newProxyInstance(ShowcaseCheck.class.getClassLoader(),
                        new Class<?>[] {com.velocitypowered.api.proxy.ProxyServer.class},
                        (p, method, arguments) -> defaultValue(method));
        de.lovinoes.velocitynetworkchat.backend.BackendBridge bridge =
                new de.lovinoes.velocitynetworkchat.backend.BackendBridge(proxy,
                        org.slf4j.LoggerFactory.getLogger("test"), "network:chat", 300);
        String bypass = config.getString("showcase.cooldown-bypass-permission", "");
        expect("the shipped config names a bypass permission", bypass,
                "velocitynetworkchat.showcase.bypasscooldown");

        ShowcaseService service = new ShowcaseService(bridge, renderer, language, true, 600, bypass, 3,
                List.of(new ShowcaseService.Kind(Protocol.ITEM, true, List.of("[item]"), "")));

        List<Component> told = new java.util.concurrent.CopyOnWriteArrayList<>();
        Player player = player(Set.of(), told);
        Component item = Component.text("look [item]");

        long start = System.currentTimeMillis();
        expect("the first showcase is sent", send(service, player, item), true);
        expect("the next one inside the cooldown is not sent at all", send(service, player, item), false);
        expect("the player is told it was not sent",
                told.size() == 1 && plain(told.get(0)).startsWith("* Message not sent."), true);
        expect("chatting without a token is never held back", send(service, player, Component.text("hi")), true);

        // Spamming through the cooldown must not push its end further out.
        Thread.sleep(Math.max(0, start + 400 - System.currentTimeMillis()));
        expect("spam near the end is still blocked", send(service, player, item), false);
        Thread.sleep(Math.max(0, start + 700 - System.currentTimeMillis()));
        expect("once the cooldown from the first use has passed, it is sent again", send(service, player, item), true);

        Player staff = player(Set.of(bypass), told);
        told.clear();
        expect("the bypass permission sends the first", send(service, staff, item), true);
        expect("and the second straight after", send(service, staff, item), true);
        expect("and the third", send(service, staff, item), true);
        expect("with no cooldown notice", told.isEmpty(), true);

        ShowcaseService noBypass = new ShowcaseService(bridge, renderer, language, true, 600, "", 3,
                List.of(new ShowcaseService.Kind(Protocol.ITEM, true, List.of("[item]"), "")));
        Player holder = player(Set.of(bypass), told);
        send(noBypass, holder, item);
        expect("an empty bypass permission lets nobody around it", send(noBypass, holder, item), false);
    }

    private static boolean send(ShowcaseService service, Player player, Component message) throws Exception {
        return service.apply(player, message).get(2, java.util.concurrent.TimeUnit.SECONDS).isPresent();
    }

    private static Player player(Set<String> permissions, List<Component> told) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(ShowcaseCheck.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUsername" -> "Lovinoes";
                    case "getUniqueId" -> id;
                    case "hasPermission" -> permissions.contains((String) arguments[0]);
                    case "getCurrentServer" -> Optional.empty();
                    case "sendMessage" -> {
                        if (arguments != null && arguments.length > 0 && arguments[0] instanceof Component component) {
                            told.add(component);
                        }
                        yield null;
                    }
                    default -> defaultValue(method);
                });
    }

    private static Component replace(ShowcaseService service, Player sender, String text, Protocol.Showcase snapshot) {
        return service.replace(sender, "lobby", Component.text(text), Optional.of(snapshot));
    }

    private static Player player(Set<String> permissions) {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(ShowcaseCheck.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getUsername" -> "Lovinoes";
                    case "getUniqueId" -> id;
                    case "hasPermission" -> permissions.contains((String) arguments[0]);
                    case "getCurrentServer" -> Optional.empty();
                    default -> defaultValue(method);
                });
    }

    private static Object defaultValue(Method method) {
        Class<?> type = method.getReturnType();
        if (type == boolean.class) {
            return false;
        }
        if (type.isPrimitive() && type != void.class) {
            return 0;
        }
        return null;
    }

    private static Protocol.Entry entry(byte group, String name, int amount) {
        return new Protocol.Entry(group, "minecraft:" + name.toLowerCase().replace(' ', '_'), amount,
                new Protocol.Line("", name));
    }

    private static String hover(Component component) {
        HoverEvent<?> hover = component.hoverEvent();
        if (hover == null || !(hover.value() instanceof Component text)) {
            return "";
        }
        return plain(text);
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static String json(Component component) {
        return GsonComponentSerializer.gson().serialize(component);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            fail(what + ": expected [" + expected + "], got [" + actual + "]");
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private ShowcaseCheck() {
    }
}
