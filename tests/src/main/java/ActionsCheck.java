import com.velocitypowered.api.command.CommandSource;
import de.lovinoes.velocitynetworkchat.PlayerActions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Builds PlayerActions from the real shipped config and checks what reaches each viewer. */
public final class ActionsCheck {

    private static final String NAME = "Lovinoes";
    private static final String MUTE_PERM = "velocitynetworkmoderation.mute";
    private static final String BAN_PERM = "velocitynetworkmoderation.ban";

    private static int failures = 0;

    private static CommandSource viewer(String... permissions) {
        return (CommandSource) java.lang.reflect.Proxy.newProxyInstance(ActionsCheck.class.getClassLoader(),
                new Class<?>[] {CommandSource.class}, (proxy, method, arguments) ->
                        method.getName().equals("hasPermission") ? Set.of(permissions).contains(arguments[0]) : null);
    }

    public static void main(String[] args) throws Exception {
        Map<String, Object> section = section();
        List<PlayerActions.Action> actions =
                PlayerActions.readActions(section.get("actions"), wording().get("actions"),
                        System.getLogger("test"));

        if (actions.size() != 4) {
            fail("expected 4 actions from the shipped config, got " + actions.size());
        } else {
            System.out.println("   ok read 4 actions");
        }
        expect("msg is ungated", actions.get(0).permission(), "");
        expect("info is ungated", actions.get(1).permission(), "");
        expect("mute is gated on the mute permission", actions.get(2).permission(), MUTE_PERM);
        expect("ban is gated on the ban permission", actions.get(3).permission(), BAN_PERM);
        if (actions.get(2).run() || actions.get(3).run()) {
            fail("a moderation button runs its command instead of suggesting it");
        } else {
            System.out.println("   ok both moderation buttons suggest rather than run");
        }

        PlayerActions live = build(section, actions, true);

        CommandSource player = viewer();
        CommandSource muteOnly = viewer(MUTE_PERM);
        CommandSource fullStaff = viewer(MUTE_PERM, BAN_PERM);

        // An ordinary player must not even learn the buttons exist.
        String asPlayer = plainRow(live, player);
        expectRow("an ordinary player sees only msg and info", asPlayer, "[msg]", "[info]");
        if (asPlayer.contains("[mute]") || asPlayer.contains("[ban]")) {
            fail("a player without permission was shown a moderation button: " + asPlayer);
        }

        expectRow("a moderator with mute only sees mute", plainRow(live, muteOnly),
                "[msg]", "[info]", "[mute]");
        if (plainRow(live, muteOnly).contains("[ban]")) {
            fail("mute permission alone revealed the ban button");
        }

        String asStaff = plainRow(live, fullStaff);
        expectRow("full staff see everything", asStaff, "[msg]", "[info]", "[mute]", "[ban]");

        // The commands behind the moderation buttons.
        String staffJson = json(live.buildLine(fullStaff, NAME).orElseThrow());
        expectContains("mute suggests the mute command", staffJson, "/mute " + NAME + " ");
        expectContains("ban suggests the ban command", staffJson, "/ban " + NAME + " ");
        expectContains("msg still suggests", staffJson, "/msg " + NAME + " ");
        expectContains("info still runs pinfo", staffJson, "/pinfo " + NAME);

        // The gold gradient has to actually render, not sit there as literal text.
        if (asStaff.contains("<gradient") || asStaff.contains("gold")) {
            fail("the gradient was not parsed: " + asStaff);
        } else {
            System.out.println("   ok the gold gradient is parsed, not literal");
        }
        if (!staffJson.contains("\"color\"")) {
            fail("the row carries no colour at all");
        } else {
            System.out.println("   ok the row is coloured");
        }

        // A viewer who may use none of the buttons gets no message at all.
        List<PlayerActions.Action> gatedOnly = List.of(actions.get(2), actions.get(3));
        PlayerActions staffOnly = build(section, gatedOnly, true);
        if (staffOnly.buildLine(player, NAME).isPresent()) {
            fail("a viewer with no usable buttons was still sent a row");
        } else {
            System.out.println("   ok no usable buttons means no message");
        }
        if (staffOnly.buildLine(fullStaff, NAME).isEmpty()) {
            fail("staff were sent nothing when they had usable buttons");
        } else {
            System.out.println("   ok staff still get their row");
        }

        checkNameHandling(live, fullStaff);
        checkMalformedEntries();

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void checkNameHandling(PlayerActions live, CommandSource viewer) {
        String name = json(live.decorate(NAME));
        expectContains("name runs the hidden command", name, "/chatactions " + NAME);
        if (!PlainTextComponentSerializer.plainText().serialize(live.decorate(NAME)).equals(NAME)) {
            fail("the decorated name no longer reads as the name");
        } else {
            System.out.println("   ok the name still reads as the name");
        }

        String[] hostile = {
                "Lovinoes ", " Lovinoes", "Lov inoes", "", "a".repeat(17),
                "Lov\"inoes", "Lov'inoes", "Lov;inoes", "Lov\ninoes", "<red>x</red>",
                "../../etc", "Lov&inoes", "§cLov",
        };
        for (String candidate : hostile) {
            if (PlayerActions.isValidName(candidate)) {
                fail("accepted a name it should not: [" + candidate + "]");
            }
        }
        if (PlayerActions.isValidName(null)) {
            fail("accepted null as a name");
        }
        System.out.println("   ok rejected " + hostile.length + " malformed names, and null");

        if (json(live.decorate("Lov inoes")).contains("run_command")) {
            fail("an unusable name still got a click");
        } else {
            System.out.println("   ok an unusable name gets a plain component");
        }
    }

    private static void checkMalformedEntries() {
        Map<String, Object> raw = new java.util.LinkedHashMap<>();
        raw.put("ok", Map.of("command", "/pinfo <player>", "type", "run"));
        raw.put("no-label", Map.of("command", "/pinfo <player>"));
        raw.put("no-command", Map.of("type", "run"));
        raw.put("not-a-section", "not a mapping");
        raw.put("bad-type", Map.of("command", "/x", "type", "explode"));
        Map<String, Object> text = Map.of(
                "ok", Map.of("label", "<green>[ok]</green>"),
                "no-label", Map.of("label", ""),
                "no-command", Map.of("label", "<red>[no command]</red>"),
                "bad-type", Map.of("label", "<green>[bad type]</green>"));
        List<PlayerActions.Action> parsed = PlayerActions.readActions(raw, text, System.getLogger("test"));
        if (parsed.size() != 2) {
            fail("expected 2 usable entries out of 5, got " + parsed.size());
        } else {
            System.out.println("   ok skipped the 3 broken entries, kept 2");
        }
        if (!parsed.get(1).run()) {
            fail("an unknown type should fall back to run");
        }
        // An entry with no permission key at all must be visible to everyone, not to nobody.
        if (!parsed.get(0).permission().isEmpty()) {
            fail("a missing permission key did not default to ungated");
        } else {
            System.out.println("   ok a missing permission key means ungated");
        }
        if (!PlayerActions.readActions(null, null, System.getLogger("test")).isEmpty()) {
            fail("a missing actions list should read as none");
        }
    }

    private static String plainRow(PlayerActions actions, CommandSource viewer) {
        Optional<Component> line = actions.buildLine(viewer, NAME);
        return line.map(component -> PlainTextComponentSerializer.plainText().serialize(component)).orElse("");
    }

    private static void expectRow(String what, String row, String... expected) {
        for (String label : expected) {
            if (!row.contains(label)) {
                fail(what + ": missing " + label + " in [" + row + "]");
                return;
            }
        }
        System.out.println("   ok " + what + " -> " + row.trim());
    }

    private static PlayerActions build(Map<String, Object> section, List<PlayerActions.Action> actions,
                                        boolean enabled) throws Exception {
        return new PlayerActions(enabled,
                String.valueOf(section.get("command")),
                String.valueOf(wording().get("name-hover")),
                String.valueOf(wording().get("line-format")),
                String.valueOf(section.get("separator")),
                actions);
    }

    private static Map<String, Object> section() throws Exception {
        return playerActions("config.yml");
    }

    private static Map<String, Object> wording() throws Exception {
        return playerActions("languages/en-us.yml");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> playerActions(String file) throws Exception {
        try (InputStream in = Files.newInputStream(
                Path.of("velocitynetworkchat/src/main/resources", file))) {
            Map<String, Object> root = new Yaml().load(in);
            return (Map<String, Object>) root.get("player-actions");
        }
    }

    private static String json(Component component) {
        return GsonComponentSerializer.gson().serialize(component);
    }

    private static void expectContains(String what, String haystack, String needle) {
        if (!haystack.contains(needle)) {
            fail(what + " (missing [" + needle + "])");
        } else {
            System.out.println("   ok " + what);
        }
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

    private ActionsCheck() {
    }
}
