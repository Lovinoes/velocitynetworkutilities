import de.lovinoes.velocitynetworkmoderation.punishment.DurationParser;
import de.lovinoes.velocitynetworkmoderation.punishment.Punishment;

import java.util.OptionalLong;

/**
 * The positional syntax "/ban Notch griefing" only works if the parser can tell a duration from
 * a reason, so the rejections matter as much as the acceptances.
 */
public final class DurationCheck {

    private static final long SECOND = 1000L;
    private static final long MINUTE = 60 * SECOND;
    private static final long HOUR = 60 * MINUTE;
    private static final long DAY = 24 * HOUR;

    private static int failures = 0;

    public static void main(String[] args) {
        accept("30s", 30 * SECOND);
        accept("15m", 15 * MINUTE);
        accept("6h", 6 * HOUR);
        accept("7d", 7 * DAY);
        accept("2w", 14 * DAY);
        accept("1mo", 30 * DAY);
        accept("1y", 365 * DAY);
        accept("1d12h", DAY + 12 * HOUR);
        accept("1d12h30m45s", DAY + 12 * HOUR + 30 * MINUTE + 45 * SECOND);
        accept("  7d  ", 7 * DAY);
        accept("7D", 7 * DAY);

        accept("perm", Punishment.PERMANENT);
        accept("permanent", Punishment.PERMANENT);
        accept("forever", Punishment.PERMANENT);
        accept("PERM", Punishment.PERMANENT);

        // Anything that is not wholly a duration is a reason, not a duration.
        reject("griefing");
        reject("7dgrief");
        reject("grief7d");
        reject("7");
        reject("d");
        reject("");
        reject("   ");
        reject(null);
        reject("7x");
        reject("-7d");
        reject("7.5d");
        reject("7 d");
        reject("mo");
        // Zero is not a duration anyone means, and must not expire instantly.
        reject("0d");
        reject("0s");
        reject("0m0s");

        // A number too big to hold must become permanent, never a wrapped time in the past.
        permanent("999999999999999999999d");
        permanent("9999999999y");
        permanent("100000000000000000d");

        describe(0, "0s");
        describe(-5, "0s");
        describe(45 * SECOND, "45s");
        describe(90 * SECOND, "1m 30s");
        describe(DAY + 3 * HOUR + 15 * MINUTE, "1d 3h 15m");
        describe(2 * DAY, "2d");

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void accept(String raw, long expected) {
        OptionalLong parsed = DurationParser.parse(raw);
        if (parsed.isEmpty()) {
            fail("rejected [" + raw + "], expected " + expected);
        } else if (parsed.getAsLong() != expected) {
            fail("[" + raw + "] parsed as " + parsed.getAsLong() + ", expected " + expected);
        } else {
            System.out.println("   ok " + raw + " -> " + expected);
        }
    }

    private static void reject(String raw) {
        OptionalLong parsed = DurationParser.parse(raw);
        if (parsed.isPresent()) {
            fail("[" + raw + "] was read as a duration (" + parsed.getAsLong() + "); it must fall through to the reason");
        } else {
            System.out.println("   ok rejected [" + raw + "]");
        }
    }

    private static void permanent(String raw) {
        OptionalLong parsed = DurationParser.parse(raw);
        if (parsed.isEmpty() || parsed.getAsLong() != Punishment.PERMANENT) {
            fail("[" + raw + "] should saturate to permanent, got " + parsed);
        } else {
            System.out.println("   ok " + raw + " saturates to permanent");
        }
    }

    private static void describe(long millis, String expected) {
        String actual = DurationParser.describe(millis);
        if (!actual.equals(expected)) {
            fail("describe(" + millis + ") gave [" + actual + "], expected [" + expected + "]");
        } else {
            System.out.println("   ok describe " + millis + " -> " + actual);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private DurationCheck() {
    }
}
