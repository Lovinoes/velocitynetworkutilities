import de.lovinoes.networkutilitiescommon.config.ConfigMigrator;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * The three-way merge.
 *
 * Without a record of what the defaults used to be, an operator's value and an old default look
 * identical, so an improved default could never reach anyone who had started the plugin once.
 * With one, a value still sitting at the previous default is fair game and a value they changed
 * is not.
 */
public final class BaselineCheck {

    private static final String V1 = """
            broadcast:
              ban: "OLD ban line"
              kick: "OLD kick line"
            other: "OLD other"
            """;
    private static final String V2 = """
            broadcast:
              ban: "NEW ban line"
              kick: "NEW kick line"
            other: "NEW other"
            """;

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);

        untouchedDefaultsAreUpdated(dir);
        customisedValuesAreKept(dir);
        firstRunOnlyRecordsTheBaseline(dir);
        baselineIsWrittenEvenWhenNothingChanges(dir);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** The case that prompted this: a message left alone must pick up the improved wording. */
    private static void untouchedDefaultsAreUpdated(Path dir) throws Exception {
        Path file = dir.resolve("untouched.yml");
        Files.writeString(file, V1, StandardCharsets.UTF_8);
        migrate(file, V1);

        ConfigMigrator.Result result = migrate(file, V2);
        Map<?, ?> broadcast = (Map<?, ?>) load(file).get("broadcast");
        if (!"NEW ban line".equals(broadcast.get("ban"))) {
            fail("an untouched default was not updated: " + broadcast.get("ban"));
        } else {
            System.out.println("   ok an untouched default is updated");
        }
        if (!"NEW other".equals(load(file).get("other"))) {
            fail("an untouched top level default was not updated");
        } else {
            System.out.println("   ok it works at the top level too");
        }
        if (!result.updated().contains("broadcast.ban")) {
            fail("the update was not reported: " + result.updated());
        } else {
            System.out.println("   ok the update is reported: " + result.updated());
        }
        if (!Files.exists(file.resolveSibling("untouched.yml.bak"))) {
            fail("no backup was written before updating");
        } else {
            System.out.println("   ok a backup was written first");
        }
    }

    /** The rule that makes the above safe: an opinion, once expressed, is respected. */
    private static void customisedValuesAreKept(Path dir) throws Exception {
        Path file = dir.resolve("customised.yml");
        Files.writeString(file, V1, StandardCharsets.UTF_8);
        migrate(file, V1);

        String mine = """
                broadcast:
                  ban: "MY OWN ban line"
                  kick: "OLD kick line"
                other: "OLD other"
                """;
        Files.writeString(file, mine, StandardCharsets.UTF_8);

        ConfigMigrator.Result result = migrate(file, V2);
        Map<?, ?> broadcast = (Map<?, ?>) load(file).get("broadcast");
        if (!"MY OWN ban line".equals(broadcast.get("ban"))) {
            fail("a customised value was overwritten: " + broadcast.get("ban"));
        } else {
            System.out.println("   ok a customised value is kept");
        }
        // The one beside it, left alone, still moves on.
        if (!"NEW kick line".equals(broadcast.get("kick"))) {
            fail("an untouched sibling was not updated: " + broadcast.get("kick"));
        } else {
            System.out.println("   ok an untouched sibling is still updated");
        }
        if (result.updated().contains("broadcast.ban")) {
            fail("a customised value was reported as updated");
        }
    }

    /**
     * There is nothing to compare against on the very first run, so values must be left alone
     * and the baseline simply recorded for next time.
     */
    private static void firstRunOnlyRecordsTheBaseline(Path dir) throws Exception {
        Path file = dir.resolve("first.yml");
        Files.writeString(file, V1, StandardCharsets.UTF_8);

        ConfigMigrator.Result result = migrate(file, V2);
        Map<?, ?> broadcast = (Map<?, ?>) load(file).get("broadcast");
        if (!"OLD ban line".equals(broadcast.get("ban"))) {
            fail("a value was changed with no baseline to justify it: " + broadcast.get("ban"));
        } else {
            System.out.println("   ok with no baseline, values are left alone");
        }
        if (result.changed()) {
            fail("the first run reported a change it did not make");
        }
        if (!Files.exists(file.resolveSibling("first.yml" + ".defaults"))) {
            fail("the baseline was not recorded on the first run");
        } else {
            System.out.println("   ok the baseline is recorded for next time");
        }

        // And now that a baseline exists, the same upgrade does reach it.
        migrate(file, V2);
        Files.writeString(file, V1, StandardCharsets.UTF_8);
        migrate(file, V1);
        migrate(file, V2);
        Map<?, ?> after = (Map<?, ?>) load(file).get("broadcast");
        if (!"NEW ban line".equals(after.get("ban"))) {
            fail("the upgrade still did not reach the config once a baseline existed");
        } else {
            System.out.println("   ok once a baseline exists the upgrade lands");
        }
    }

    /** An up to date config still has to end up with a baseline, or it never gets one. */
    private static void baselineIsWrittenEvenWhenNothingChanges(Path dir) throws Exception {
        Path file = dir.resolve("same.yml");
        Files.writeString(file, V2, StandardCharsets.UTF_8);
        Path baseline = file.resolveSibling("same.yml.defaults");
        Files.deleteIfExists(baseline);

        ConfigMigrator.Result result = migrate(file, V2);
        if (result.changed()) {
            fail("an identical config reported a change");
        } else if (!Files.exists(baseline)) {
            fail("no baseline was recorded for an already current config");
        } else if (!Files.readString(file, StandardCharsets.UTF_8).equals(V2)) {
            fail("an already current config was rewritten");
        } else {
            System.out.println("   ok an unchanged config is untouched but still gets a baseline");
        }
    }

    private static ConfigMigrator.Result migrate(Path file, String defaults) throws Exception {
        try (InputStream in = new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8))) {
            return ConfigMigrator.migrate(file, in);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(Path file) throws Exception {
        try (InputStream in = Files.newInputStream(file)) {
            return (Map<String, Object>) new Yaml().load(in);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private BaselineCheck() {
    }
}
