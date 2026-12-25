import de.lovinoes.networkutilitiescommon.config.DatabaseType;
import de.lovinoes.networkutilitiescommon.config.Dates;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * A mistyped config line must never be the reason a plugin does not load. These all used to
 * throw during startup, which for the core module takes the whole suite with it.
 */
public final class RobustCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("config.yml"), """
                database:
                  type: "MARIABD"
                messaging:
                  provider: ""
                good:
                  type: "sqlite"
                numbers: [10, 30, 7]
                mixed: ["a", 5, true]
                notalist: "just a string"
                """, StandardCharsets.UTF_8);

        YamlConfig config = YamlConfig.load(dir, "config.yml",
                new java.net.URLClassLoader(new java.net.URL[0], null));

        // A typo falls back instead of throwing.
        expect("a misspelled enum falls back",
                config.getEnum("database.type", DatabaseType.MARIADB), DatabaseType.MARIADB);
        expect("an empty enum value falls back",
                config.getEnum("messaging.provider", DatabaseType.SQLITE), DatabaseType.SQLITE);
        expect("a missing key falls back",
                config.getEnum("nothing.here", DatabaseType.MYSQL), DatabaseType.MYSQL);
        // And a correct one, in any casing, still works.
        expect("a valid value is read, case insensitively",
                config.getEnum("good.type", DatabaseType.MARIADB), DatabaseType.SQLITE);

        // A list of numbers must come back as usable strings, not blow up at the use site.
        List<String> numbers = config.getStringList("numbers");
        expect("numbers become strings", numbers, List.of("10", "30", "7"));
        try {
            for (String value : numbers) {
                value.toLowerCase(Locale.ROOT);
            }
            System.out.println("   ok the elements really are strings");
        } catch (ClassCastException e) {
            fail("a list of numbers still yields a ClassCastException at the use site");
        }
        expect("mixed types become strings", config.getStringList("mixed"), List.of("a", "5", "true"));
        expect("a non list reads as empty", config.getStringList("notalist"), List.of());
        expect("a missing list reads as empty", config.getStringList("absent"), List.of());

        // A bad date pattern must not throw.
        try {
            var formatter = Dates.formatter("dd.MM.yyyy QQQQQQQ", "dd.MM.yyyy HH:mm", Locale.GERMANY);
            String rendered = formatter.format(java.time.Instant.ofEpochMilli(1_800_000_000_000L));
            if (rendered.isBlank()) {
                fail("the fallback formatter produced nothing");
            } else {
                System.out.println("   ok a bad date pattern falls back and still formats: " + rendered);
            }
        } catch (RuntimeException e) {
            fail("a bad date pattern still throws: " + e);
        }
        try {
            var formatter = Dates.formatter("dd.MM.yyyy HH:mm", "x", Locale.GERMANY);
            System.out.println("   ok a good date pattern is used: "
                    + formatter.format(java.time.Instant.ofEpochMilli(1_800_000_000_000L)));
        } catch (RuntimeException e) {
            fail("a valid date pattern was rejected: " + e);
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            fail(what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private RobustCheck() {
    }
}
