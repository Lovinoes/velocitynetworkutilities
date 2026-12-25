package de.lovinoes.velocitynetworkplayerinfo.command;

import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Checks the click-to-copy name survives being nested inside a MiniMessage format, which is
 * where it would quietly break: the event lives on an inner component, and the format wraps it.
 */
public final class ClickCheck {

    private static final String UUID = "069a79f4-44e9-4726-a5be-fca90e38aaf5";
    private static final String NAME = "Lovinoes";

    private static int failures = 0;
    private static Method builder;

    public static void main(String[] args) throws Exception {
        String tooltip = shippedTooltip();
        System.out.println("shipped tooltip: " + tooltip);

        Component name = build(NAME, UUID, tooltip);

        // 1. Bare component carries the event.
        String bare = json(name);
        expectContains("bare name has copy_to_clipboard", bare, "copy_to_clipboard");
        expectContains("bare name copies the real UUID", bare, UUID);

        // 2. Wrapped in the shipped line format, the event must still be there.
        Component line = ChatColorParser.parse("<gray><player></gray>", Placeholder.component("player", name));
        String wrapped = json(line);
        expectContains("wrapped in <gray> keeps copy_to_clipboard", wrapped, "copy_to_clipboard");
        expectContains("wrapped keeps the UUID", wrapped, UUID);
        expectContains("wrapped keeps the hover", wrapped, "show_text");
        if (!PlainTextComponentSerializer.plainText().serialize(line).equals(NAME)) {
            fail("wrapped line no longer reads as just the name: "
                    + PlainTextComponentSerializer.plainText().serialize(line));
        } else {
            System.out.println("   ok wrapped line still reads as " + NAME);
        }

        // 3. Inside the status format, which also uses <player>.
        Component status = ChatColorParser.parse(
                "  <gray>Status:</gray> <green>Online</green> <player>", Placeholder.component("player", name));
        expectContains("status format keeps copy_to_clipboard", json(status), "copy_to_clipboard");

        // 4. An empty tooltip must give a plain, inert name.
        Component plain = build(NAME, UUID, "");
        String plainJson = json(plain);
        if (plainJson.contains("copy_to_clipboard") || plainJson.contains("show_text")) {
            fail("an empty tooltip still produced a clickable name: " + plainJson);
        } else {
            System.out.println("   ok empty tooltip gives a plain name");
        }

        // 5. The tooltip's own <uuid> placeholder must resolve, not print literally.
        String hover = json(build(NAME, UUID, "<gray>copy <uuid></gray>"));
        if (hover.contains("<uuid>")) {
            fail("the tooltip printed a literal <uuid> instead of resolving it");
        } else {
            expectContains("tooltip resolves <uuid>", hover, UUID);
        }

        // 6. uuid is a known placeholder now, and is always available, so no line is skipped
        //    just for using it.
        if (skip("<uuid>", java.util.Set.of("player", "uuid", "first_login", "last_login", "status"))) {
            fail("a line using <uuid> was skipped although uuid is always supplied");
        } else {
            System.out.println("   ok <uuid> lines are never skipped");
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    @SuppressWarnings("unchecked")
    private static String shippedTooltip() throws Exception {
        try (InputStream in = Files.newInputStream(
                Path.of("velocitynetworkplayerinfo", "src", "main", "resources", "languages", "en-us.yml"))) {
            Map<String, Object> root = new Yaml().load(in);
            Map<String, Object> pinfo = (Map<String, Object>) root.get("pinfo");
            Object value = pinfo.get("copy-uuid-tooltip");
            if (value == null) {
                fail("en-us.yml has no pinfo.copy-uuid-tooltip");
                return "";
            }
            return String.valueOf(value);
        }
    }

    private static String json(Component component) {
        return GsonComponentSerializer.gson().serialize(component);
    }

    private static void expectContains(String what, String haystack, String needle) {
        if (!haystack.contains(needle)) {
            fail(what + " (missing " + needle + ") in " + haystack);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static Component build(String username, String uuid, String tooltip) {
        try {
            if (builder == null) {
                builder = PlayerInfoCommand.class.getDeclaredMethod(
                        "clickableName", String.class, String.class, String.class);
                builder.setAccessible(true);
            }
            return (Component) builder.invoke(null, username, uuid, tooltip);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean skip(String line, java.util.Set<String> available) {
        try {
            Method method = PlayerInfoCommand.class.getDeclaredMethod("skip", String.class, java.util.Set.class);
            method.setAccessible(true);
            return (boolean) method.invoke(null, line, available);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private ClickCheck() {
    }

    static {
        List.of();
    }
}
