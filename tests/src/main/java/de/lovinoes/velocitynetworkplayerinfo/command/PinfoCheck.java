package de.lovinoes.velocitynetworkplayerinfo.command;

import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import de.lovinoes.playeruuidcachevelocity.PlayerRecord;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Checks which /pinfo lines are printed for which player, using the shipped language files. */
public final class PinfoCheck {

    private static int failures = 0;

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        // skip(): only known placeholders without a value drop a line.
        expect("a line with a value is kept", PlayerInfoCommand.skip("<gray><player></gray>", Set.of("player")), false);
        expect("a line missing its value is skipped", PlayerInfoCommand.skip("seen <last_seen>", Set.of("player")), true);
        expect("a MiniMessage tag is not a placeholder", PlayerInfoCommand.skip("<gray>hi</gray>", Set.of()), false);
        expect("an unknown tag is left alone", PlayerInfoCommand.skip("<whatever>", Set.of()), false);
        expect("a blank spacer line is kept", PlayerInfoCommand.skip("", Set.of()), false);
        expect("server is skipped while offline", PlayerInfoCommand.skip("on <server>", Set.of("player", "status")), true);

        // lastSeenFor(): a hidden vanished player never shows a logout older than the login.
        Method lastSeen = PlayerInfoCommand.class.getDeclaredMethod("lastSeenFor", PlayerRecord.class, boolean.class);
        lastSeen.setAccessible(true);
        PlayerRecord midSession = new PlayerRecord(UUID.randomUUID(), "Lovinoes", 1_000L, 9_000L, 5_000L);
        expect("really offline: the recorded logout", lastSeen.invoke(null, midSession, false), 5_000L);
        expect("hidden by vanish: raised to the login", lastSeen.invoke(null, midSession, true), 9_000L);
        PlayerRecord never = new PlayerRecord(UUID.randomUUID(), "Fresh", 1_000L, 1_000L, 0L);
        expect("never logged out: nothing to show", lastSeen.invoke(null, never, false), 0L);

        // The shipped lines, for every language: an online player gets no last-seen line, an
        // offline one gets it, and one who never logged out does not.
        for (String code : List.of("en-us", "de-de", "de-de-mixed")) {
            Map<String, Object> root;
            try (InputStream in = Files.newInputStream(Path.of("velocitynetworkplayerinfo", "src", "main",
                    "resources", "languages", code + ".yml"))) {
                root = new Yaml().load(in);
            }
            Map<String, Object> pinfo = (Map<String, Object>) root.get("pinfo");
            List<String> lines = (List<String>) pinfo.get("lines");
            Map<String, Object> status = (Map<String, Object>) pinfo.get("status");

            List<String> online = render(lines, values(true, true, String.valueOf(status.get("online"))));
            List<String> offline = render(lines, values(false, true, String.valueOf(status.get("offline"))));
            List<String> fresh = render(lines, values(false, false, String.valueOf(status.get("offline"))));

            expect(code + ": online prints one line fewer than offline", online.size(), offline.size() - 1);
            expect(code + ": never logged out prints no last seen", fresh.size(), offline.size() - 1);
            expect(code + ": online names the server", String.join("\n", online).contains("lobby"), true);
            expect(code + ": offline shows the logout", String.join("\n", offline).contains("LOGOUT"), true);
            expect(code + ": online hides the logout", String.join("\n", online).contains("LOGOUT"), false);
            for (List<String> printed : List.of(online, offline, fresh)) {
                expect(code + ": the name leads", printed.get(0), "Lovinoes");
                for (String line : printed) {
                    if (line.contains("<") && line.contains(">")) {
                        fail(code + ": a tag was printed literally: " + line);
                    }
                }
            }
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static Map<String, Component> values(boolean online, boolean loggedOut, String statusFormat) {
        Component name = PlayerInfoCommand.clickableName("Lovinoes", UUID.randomUUID().toString(), "<uuid>");
        Map<String, Component> values = new LinkedHashMap<>();
        values.put("player", name);
        values.put("uuid", Component.text("uuid"));
        values.put("first_login", Component.text("FIRST"));
        values.put("last_login", Component.text("LOGIN"));
        if (online) {
            values.put("server", Component.text("lobby"));
            values.put("status", ChatColorParser.parse(statusFormat,
                    Placeholder.component("player", name), Placeholder.unparsed("server", "lobby")));
        } else {
            values.put("status", ChatColorParser.parse(statusFormat, Placeholder.component("player", name)));
            if (loggedOut) {
                values.put("last_seen", Component.text("LOGOUT"));
            }
        }
        return values;
    }

    private static List<String> render(List<String> lines, Map<String, Component> values) {
        TagResolver[] resolvers = values.entrySet().stream()
                .map(entry -> (TagResolver) Placeholder.component(entry.getKey(), entry.getValue()))
                .toArray(TagResolver[]::new);
        List<String> printed = new ArrayList<>();
        for (String line : lines) {
            if (!PlayerInfoCommand.skip(line, values.keySet())) {
                printed.add(PlainTextComponentSerializer.plainText().serialize(ChatColorParser.parse(line, resolvers)));
            }
        }
        return printed;
    }

    private static void expect(String what, Object actual, Object wanted) {
        if (!java.util.Objects.equals(actual, wanted)) {
            fail(what + ": got " + actual + ", wanted " + wanted);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private PinfoCheck() {
    }
}
