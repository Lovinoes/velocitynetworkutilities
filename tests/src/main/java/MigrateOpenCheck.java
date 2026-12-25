import de.lovinoes.networkutilitiescommon.config.ConfigMigrator;
import de.lovinoes.networkutilitiescommon.config.Language;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Open sections: what the operator adds to one is kept, what they delete stays deleted, and
 * everything outside one behaves exactly as before.
 */
public final class MigrateOpenCheck {

    private static int failures = 0;

    private static final String V1 = """
            # top
            language: en-us
            obsolete-soon: 1

            channels:
              # the global one
              GLOBAL:
                permission: "g"
                read-permission: ""
                scope: NETWORK
              STAFF:
                permission: "s"
                scope: NETWORK

            other:
              a: 1
              b: 2
            """;

    /** V1 with: obsolete-soon gone, GLOBAL scope default changed, GLOBAL.cooldown new, NEWS new, other.c new. */
    private static final String V2 = """
            # top
            language: en-us

            channels:
              # the global one
              GLOBAL:
                permission: "g"
                read-permission: ""
                scope: SERVER
                cooldown: 5
              STAFF:
                permission: "s"
                scope: NETWORK
              # brand new
              NEWS:
                permission: "n"
                scope: NETWORK

            other:
              a: 1
              b: 2
              c: 3
            """;

    private static final Set<String> OPEN = Set.of("channels");

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        wipe(root);
        Files.createDirectories(root);

        operatorEntriesSurvive(root.resolve("a"));
        upgradeRespectsTheOperator(root.resolve("b"));
        withoutBaseline(root.resolve("c"));
        closedIsUnchanged(root.resolve("d"));
        nestedOpenPath(root.resolve("e"));
        shippedFiles(root.resolve("f"));
        pinned(root.resolve("g"));

        failures += Fakes.failures;
        Fakes.failures = 0;
        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** Same version before and after: nothing the operator did may be undone, or even touched. */
    private static void operatorEntriesSurvive(Path dir) throws Exception {
        System.out.println("== same version");
        Files.createDirectories(dir);
        Path file = dir.resolve("config.yml");

        // First start records the baseline.
        Files.writeString(file, V1);
        migrate(file, V1, OPEN);

        String edited = V1
                .replace("  STAFF:\n    permission: \"s\"\n    scope: NETWORK\n",
                        "  TRADE:\n    permission: \"t\"\n    scope: NETWORK\n    my-own-note: hello\n")
                .replace("    read-permission: \"\"\n", "");
        expect("the test edit applied", edited.contains("TRADE") && !edited.contains("STAFF")
                && !edited.contains("read-permission"), true);
        Files.writeString(file, edited);

        ConfigMigrator.Result result = migrate(file, V1, OPEN);
        expect("nothing is reported as changed", result.changed(), false);
        expect("the file is not rewritten at all", Files.readString(file), edited);

        Map<String, Object> channels = section(dir, "channels");
        expect("the added channel is kept", channels.containsKey("TRADE"), true);
        expect("the deleted channel stays deleted", channels.containsKey("STAFF"), false);
        expect("a deleted option inside a shipped channel stays deleted",
                ((Map<?, ?>) channels.get("GLOBAL")).containsKey("read-permission"), false);
        expect("an option of the operator's own inside their channel is kept",
                ((Map<?, ?>) channels.get("TRADE")).get("my-own-note"), "hello");

        // Without the open section the same file loses the channel, which is the old behaviour
        // and what this is for.
        Files.writeString(file, edited);
        ConfigMigrator.Result closed = migrate(file, V1, Set.of());
        expect("closed: the added channel is removed", closed.removed().contains("channels.TRADE"), true);
        expect("closed: the deleted channel comes back", closed.added().contains("channels.STAFF"), true);
    }

    /** A new version: its additions arrive, untouched values follow it, the operator's choices stand. */
    private static void upgradeRespectsTheOperator(Path dir) throws Exception {
        System.out.println("== upgrade");
        Files.createDirectories(dir);
        Path file = dir.resolve("config.yml");
        Files.writeString(file, V1);
        migrate(file, V1, OPEN);

        // The operator: adds TRADE, deletes STAFF, changes GLOBAL's permission.
        String edited = V1
                .replace("  STAFF:\n    permission: \"s\"\n    scope: NETWORK\n",
                        "  TRADE:\n    permission: \"t\"\n    scope: NETWORK\n")
                .replace("permission: \"g\"", "permission: \"mine\"");
        Files.writeString(file, edited);

        ConfigMigrator.Result result = migrate(file, V2, OPEN);
        System.out.println("   added " + result.added() + " removed " + result.removed() + " updated " + result.updated());
        Map<String, Object> channels = section(dir, "channels");
        Map<?, ?> global = (Map<?, ?>) channels.get("GLOBAL");

        expect("their channel is kept", channels.containsKey("TRADE"), true);
        expect("the channel they deleted is not brought back", channels.containsKey("STAFF"), false);
        expect("a channel new in this version is added", channels.containsKey("NEWS"), true);
        expect("an option new in this version is added to a shipped channel", global.get("cooldown"), 5);
        expect("a value they changed is kept", global.get("permission"), "mine");
        expect("a value they never touched follows the new default", global.get("scope"), "SERVER");
        expect("outside: an option that no longer exists is removed", result.removed(), List.of("obsolete-soon"));
        expect("outside: a new option is added", result.added().contains("other.c"), true);
        expect("reported as added: exactly the new things",
                Set.copyOf(result.added()), Set.of("channels.GLOBAL.cooldown", "channels.NEWS", "other.c"));
        expect("reported as updated: exactly the untouched default", result.updated(), List.of("channels.GLOBAL.scope"));
        expect("the comment of the new channel came with it", Files.readString(file).contains("# brand new"), true);
        expect("a backup was kept", Files.exists(dir.resolve("config.yml.bak")), true);

        // And the start after that changes nothing more.
        String settled = Files.readString(file);
        expect("the next start changes nothing", migrate(file, V2, OPEN).changed(), false);
        expect("and leaves the file alone", Files.readString(file), settled);
    }

    /** No record of the last version: nothing of theirs is removed, and what is missing is added. */
    private static void withoutBaseline(Path dir) throws Exception {
        System.out.println("== no baseline");
        Files.createDirectories(dir);
        Path file = dir.resolve("config.yml");
        Files.writeString(file, V1.replace("  STAFF:\n    permission: \"s\"\n    scope: NETWORK\n",
                "  TRADE:\n    permission: \"t\"\n  ODD: just-a-value\n"));
        ConfigMigrator.Result result = migrate(file, V1, OPEN);
        Map<String, Object> channels = section(dir, "channels");
        expect("their channel is kept", channels.containsKey("TRADE"), true);
        expect("an entry of an unexpected shape is theirs too", channels.get("ODD"), "just-a-value");
        expect("a missing shipped channel is added, there being no way to tell", channels.containsKey("STAFF"), true);
        expect("nothing is removed", result.removed(), List.of());
    }

    /** Everything outside an open section, and every file without one, behaves as it always did. */
    private static void closedIsUnchanged(Path dir) throws Exception {
        System.out.println("== closed sections");
        Files.createDirectories(dir);
        Path file = dir.resolve("config.yml");
        Files.writeString(file, V1);
        migrate(file, V1, OPEN);

        Files.writeString(file, V1.replace("  b: 2\n", "  zzz: 9\n"));
        ConfigMigrator.Result result = migrate(file, V1, OPEN);
        expect("an unknown option outside is removed", result.removed(), List.of("other.zzz"));
        expect("a deleted option outside is put back", result.added(), List.of("other.b"));
    }

    /** An open section below the top level, and one that is not there at all. */
    private static void nestedOpenPath(Path dir) throws Exception {
        System.out.println("== nested path");
        Files.createDirectories(dir);
        String shipped = """
                actions-root:
                  enabled: true
                  actions:
                    msg:
                      type: suggest
                    ban:
                      type: suggest
                """;
        Path file = dir.resolve("config.yml");
        Files.writeString(file, shipped);
        migrate(file, shipped, Set.of("actions-root.actions", "not.there"));
        Files.writeString(file, shipped.replace("    ban:\n      type: suggest\n", "    report:\n      type: run\n")
                .replace("  enabled: true\n", "  enabled: true\n  stray: 1\n"));
        ConfigMigrator.Result result = migrate(file, shipped, Set.of("actions-root.actions", "not.there"));
        Map<?, ?> actions = (Map<?, ?>) section(dir, "actions-root").get("actions");
        expect("their button is kept", actions.containsKey("report"), true);
        expect("the button they deleted stays deleted", actions.containsKey("ban"), false);
        expect("its parent is not open: a stray option there is removed", result.removed(), List.of("actions-root.stray"));
    }

    /**
     * The new default database must never reach an install that already has one: an operator who
     * left "type: MARIADB" as shipped would start with an empty PostgreSQL and no bans.
     */
    private static void pinned(Path dir) throws Exception {
        System.out.println("== pinned options");
        Files.createDirectories(dir);
        // The core config as first published, started once, which records it as the baseline.
        String old = Files.readString(Path.of("tests/old-configs/velocitynetworkutilities.yml")).replace("\r\n", "\n");
        Files.writeString(dir.resolve("config.yml"), old);
        migrate(dir.resolve("config.yml"), old, Set.of());
        ClassLoader loader = new URLClassLoader(
                new URL[] {Path.of("velocitynetworkutilities/src/main/resources").toUri().toURL()}, null);

        for (int start = 1; start <= 2; start++) {
            YamlConfig config = YamlConfig.load(dir, "config.yml", "config.yml", loader, Set.of(),
                    Set.of("database", "messaging"));
            Fakes.expect("start " + start + ": still on MariaDB", config.getString("database.type", ""), "MARIADB");
            Fakes.expect("start " + start + ": still on its port", config.getInt("database.port", 0), 3306);
            Fakes.expect("start " + start + ": still the same messaging", config.getString("messaging.provider", ""),
                    "PLUGIN_MESSAGING");
        }

        Path fresh = dir.resolve("fresh");
        YamlConfig config = YamlConfig.load(fresh, "config.yml", "config.yml", loader, Set.of(),
                Set.of("database", "messaging"));
        Fakes.expect("a new install gets PostgreSQL", config.getString("database.type", ""), "POSTGRESQL");
        Fakes.expect("and Valkey", config.getString("messaging.provider", ""), "VALKEY");
    }

    /** The real files, through the same calls the plugins make. */
    private static void shippedFiles(Path dir) throws Exception {
        System.out.println("== shipped files");
        Path chat = dir.resolve("chat");
        Files.createDirectories(chat);
        ClassLoader chatLoader = new URLClassLoader(
                new URL[] {Path.of("velocitynetworkchat/src/main/resources").toUri().toURL()}, null);
        Set<String> own = Set.of("channels", "player-actions.actions");

        // First start writes everything out.
        YamlConfig config = YamlConfig.load(chat, "config.yml", "config.yml", chatLoader, own);
        Language.load(chat, config, chatLoader, own);
        // Second start records the baselines.
        config = YamlConfig.load(chat, "config.yml", "config.yml", chatLoader, own);
        Language.load(chat, config, chatLoader, own);

        Path configFile = chat.resolve("config.yml");
        String edited = Files.readString(configFile).replace("\r\n", "\n")
                .replace("\n  NEAR:\n    permission: \"velocitynetworkchat.channel.near\"\n    read-permission: \"\"\n"
                        + "    command-triggers: [\"n\", \"near\"]\n    prefix-trigger: \"\"\n    scope: SERVER\n    distance: 64\n", "\n")
                .replace("\nvault:", "\n  TRADE:\n    permission: \"\"\n    command-triggers: [\"t\"]\n    prefix-trigger: \"$\"\n"
                        + "    scope: NETWORK\n    distance: 0\n\nvault:")
                .replace("    ban:\n      type: suggest\n      command: \"/ban <player> \"\n"
                        + "      permission: \"velocitynetworkmoderation.ban\"\n",
                        "    report:\n      type: suggest\n      command: \"/report <player> \"\n");
        expect("the config edit applied", edited.contains("TRADE") && !edited.contains("NEAR:")
                && edited.contains("report:") && !edited.contains("\"/ban <player> \""), true);
        Files.writeString(configFile, edited);

        Path languageFile = chat.resolve("languages/en-us.yml");
        String languageEdited = Files.readString(languageFile).replace("\r\n", "\n")
                .replace("\n# [item], [inv] and [pos]. <player> is the sender",
                        "  TRADE:\n    display-name: \"Trade\"\n    format: \"<gold>[T]</gold> <player>: <message>\"\n"
                                + "\n# [item], [inv] and [pos]. <player> is the sender")
                .replace("    ban:\n      label: \"<gradient:gold:yellow>[ban]</gradient>\"\n      hover: \"<gray>Ban <player></gray>\"\n",
                        "    report:\n      label: \"<red>[report]</red>\"\n      hover: \"<gray>Report <player></gray>\"\n");
        expect("the language edit applied", languageEdited.contains("Trade") && languageEdited.contains("[report]")
                && !languageEdited.contains("[ban]"), true);
        Files.writeString(languageFile, languageEdited);

        config = YamlConfig.load(chat, "config.yml", "config.yml", chatLoader, own);
        YamlConfig language = Language.load(chat, config, chatLoader, own);

        expect("config.yml is left exactly as edited", Files.readString(configFile).replace("\r\n", "\n"), edited);
        expect("the language file is left exactly as edited", Files.readString(languageFile).replace("\r\n", "\n"), languageEdited);
        expect("channels as the operator has them", List.copyOf(config.getSection("channels").keySet()),
                List.of("LOCAL", "GLOBAL", "STAFF", "TRADE"));
        expect("buttons as the operator has them", List.copyOf(config.getSection("player-actions.actions").keySet()),
                List.of("msg", "info", "mute", "report"));
        expect("their channel has its wording", language.getString("channels.TRADE.display-name", ""), "Trade");
        expect("their button has its wording", language.getString("player-actions.actions.report.label", ""),
                "<red>[report]</red>");

        // The word list, with a category of the operator's own and a shipped one deleted.
        Path moderation = dir.resolve("moderation");
        Files.createDirectories(moderation);
        ClassLoader moderationLoader = new URLClassLoader(
                new URL[] {Path.of("velocitynetworkmoderation/src/main/resources").toUri().toURL()}, null);
        Set<String> categories = Set.of("categories");
        YamlConfig.load(moderation, "filter.yml", "filter.yml", moderationLoader, categories);
        YamlConfig.load(moderation, "filter.yml", "filter.yml", moderationLoader, categories);
        Path filterFile = moderation.resolve("filter.yml");
        String filterEdited = Files.readString(filterFile).replace("\r\n", "\n")
                .replace("\n  custom:\n    enabled: true\n    action: censor\n    counts: true\n    words: []\n",
                        "\n  myserver:\n    enabled: true\n    action: block\n    counts: false\n    words: [\"rivalserver\"]\n")
                .replace("  mild:\n    enabled: false", "  mild:\n    enabled: true");
        expect("the filter edit applied", filterEdited.contains("myserver") && !filterEdited.contains("\n  custom:")
                && filterEdited.contains("  mild:\n    enabled: true"), true);
        Files.writeString(filterFile, filterEdited);
        YamlConfig filter = YamlConfig.load(moderation, "filter.yml", "filter.yml", moderationLoader, categories);
        expect("filter.yml is left exactly as edited", Files.readString(filterFile).replace("\r\n", "\n"), filterEdited);
        expect("their category is there", filter.getSection("categories").containsKey("myserver"), true);
        expect("the one they deleted is not", filter.getSection("categories").containsKey("custom"), false);
        expect("the switch they flipped stays flipped", filter.getBoolean("categories.mild.enabled", false), true);
    }

    // ------------------------------------------------------------------------------ helpers

    private static ConfigMigrator.Result migrate(Path file, String defaults, Set<String> open) throws Exception {
        return ConfigMigrator.migrate(file, new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8)), open);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Path dir, String name) throws Exception {
        Map<String, Object> root = new org.yaml.snakeyaml.Yaml().load(Files.readString(dir.resolve("config.yml")));
        return (Map<String, Object>) root.get(name);
    }

    private static void wipe(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    private static void expect(String what, Object actual, Object wanted) {
        if (!Objects.equals(actual, wanted)) {
            failures++;
            System.out.println(" FAIL " + what + ": got " + actual + ", wanted " + wanted);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private MigrateOpenCheck() {
    }
}
