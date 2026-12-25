import de.lovinoes.networkutilitiescommon.config.ConfigMigrator;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The migrator rules added for the list-to-section change, and for keeping operator order. */
public final class MigrateShapeCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);

        checkListBecomesSection(dir);
        checkOperatorOrderKept(dir);
        checkNewNestedKeyArrives(dir);
        checkUnrelatedFileRefused(dir);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /**
     * The exact shape of the buttons problem: an option that used to be a list of entries is now
     * a section of named entries, so new entries can be added to a config already edited.
     */
    private static void checkListBecomesSection(Path dir) throws Exception {
        String user = """
                actions:
                  - label: msg
                  - label: info
                other: keep me
                """;
        String shipped = """
                actions:
                  msg:
                    label: msg
                  info:
                    label: info
                  ban:
                    label: ban
                other: default
                """;
        ConfigMigrator.Result result = migrate(dir.resolve("shape.yml"), user, shipped);
        Map<String, Object> after = load(dir.resolve("shape.yml"));

        if (!(after.get("actions") instanceof Map<?, ?> actions)) {
            fail("the list was not upgraded to a section: " + after.get("actions"));
            return;
        }
        if (!actions.containsKey("ban")) {
            fail("the new entry did not arrive: " + actions.keySet());
        } else {
            System.out.println("   ok a list becomes a section and gains the new entry");
        }
        if (!"keep me".equals(after.get("other"))) {
            fail("an unrelated value was overwritten: " + after.get("other"));
        } else {
            System.out.println("   ok unrelated values are untouched by a shape change");
        }
        if (!result.added().contains("actions") || !result.removed().contains("actions")) {
            fail("the shape change was not reported: +" + result.added() + " -" + result.removed());
        } else {
            System.out.println("   ok the shape change is reported, not silent");
        }
    }

    /** An operator who rearranged their file must not have it rearranged back. */
    private static void checkOperatorOrderKept(Path dir) throws Exception {
        String user = """
                zebra: 1
                apple: 2
                mango: 3
                """;
        String shipped = """
                apple: 9
                mango: 9
                zebra: 9
                newest: 9
                """;
        migrate(dir.resolve("order.yml"), user, shipped);
        List<String> order = topLevelOrder(dir.resolve("order.yml"));
        List<String> expected = List.of("zebra", "apple", "mango", "newest");
        if (!order.equals(expected)) {
            fail("expected " + expected + ", got " + order);
        } else {
            System.out.println("   ok operator order kept, new key appended: " + order);
        }
    }

    /** The ordinary case still has to work: a new key inside an existing section. */
    private static void checkNewNestedKeyArrives(Path dir) throws Exception {
        String user = """
                section:
                  existing: mine
                """;
        String shipped = """
                section:
                  existing: default
                  added: default
                """;
        migrate(dir.resolve("nested.yml"), user, shipped);
        Map<String, Object> after = load(dir.resolve("nested.yml"));
        Map<?, ?> section = (Map<?, ?>) after.get("section");
        if (!"mine".equals(section.get("existing"))) {
            fail("an existing nested value was overwritten: " + section.get("existing"));
        } else if (!section.containsKey("added")) {
            fail("a new nested key did not arrive: " + section.keySet());
        } else {
            System.out.println("   ok a new nested key arrives without touching existing values");
        }
    }

    /** The guard against being handed an unrelated file as the defaults. */
    private static void checkUnrelatedFileRefused(Path dir) throws Exception {
        String user = """
                moderation: yes
                tables: mine
                """;
        String shipped = """
                database: no
                messaging: no
                """;
        Path file = dir.resolve("unrelated.yml");
        ConfigMigrator.Result result = migrate(file, user, shipped);
        if (result.changed()) {
            fail("an unrelated defaults file was allowed to rewrite the config");
        } else if (!Files.readString(file, StandardCharsets.UTF_8).equals(user)) {
            fail("the config was modified despite being refused");
        } else {
            System.out.println("   ok unrelated defaults are refused and the file is untouched");
        }
    }

    private static ConfigMigrator.Result migrate(Path file, String user, String shipped) throws Exception {
        Files.writeString(file, user, StandardCharsets.UTF_8);
        try (InputStream defaults = new ByteArrayInputStream(shipped.getBytes(StandardCharsets.UTF_8))) {
            return ConfigMigrator.migrate(file, defaults);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(Path file) throws Exception {
        try (InputStream in = Files.newInputStream(file)) {
            return (Map<String, Object>) new Yaml().load(in);
        }
    }

    private static List<String> topLevelOrder(Path file) throws Exception {
        List<String> keys = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank() && !line.startsWith(" ") && !line.startsWith("#") && line.contains(":")) {
                keys.add(line.substring(0, line.indexOf(':')).trim());
            }
        }
        return keys;
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private MigrateShapeCheck() {
    }
}
