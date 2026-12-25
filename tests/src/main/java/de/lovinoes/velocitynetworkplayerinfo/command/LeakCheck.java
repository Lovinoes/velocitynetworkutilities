package de.lovinoes.velocitynetworkplayerinfo.command;

import de.lovinoes.playeruuidcachevelocity.PlayerRecord;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Drives the real PlayerInfoCommand.lastSeenFor.
 *
 * The property that matters is that a viewer can never tell a vanished player apart from one
 * who really logged out. The give-away was a "last seen" earlier than the "last login", which
 * cannot happen for a player who actually left.
 */
public final class LeakCheck {

    private static int failures = 0;
    private static Method method;

    private static final long HOUR = 3_600_000L;
    private static final long NOW = 1_800_000_000_000L;

    public static void main(String[] args) {
        // A player who really logged out: login, then logout two hours later.
        PlayerRecord offline = record(NOW - 4 * HOUR, NOW - 2 * HOUR);
        expect("genuinely offline, untouched", offline, false, NOW - 2 * HOUR);

        // Vanished mid-session: the recorded logout is from the PREVIOUS session, so it lands
        // before this session's login. This is the leak.
        PlayerRecord vanished = record(NOW - HOUR, NOW - 5 * HOUR);
        long leaked = invoke(vanished, false);
        if (leaked >= vanished.lastLogin()) {
            fail("test setup wrong: the unfixed value should be earlier than the login");
        } else {
            System.out.println("   ok reproduced the leak: last_seen " + leaked
                    + " < last_login " + vanished.lastLogin());
        }
        expect("vanished and hidden, raised to the login", vanished, true, NOW - HOUR);

        // Never recorded a logout at all.
        PlayerRecord firstSession = record(NOW - HOUR, 0);
        expect("vanished, no logout ever recorded", firstSession, true, NOW - HOUR);
        expect("offline, no logout ever recorded", firstSession, false, 0);

        // The invariant, over a wide spread of session shapes.
        long[] logins = {0, 1, NOW - 10 * HOUR, NOW - HOUR, NOW};
        long[] logouts = {0, 1, NOW - 20 * HOUR, NOW - 5 * HOUR, NOW - HOUR, NOW};
        int checked = 0;
        for (long login : logins) {
            for (long logout : logouts) {
                PlayerRecord any = record(login, logout);
                long shown = invoke(any, true);
                if (shown < login) {
                    fail("hidden vanished player still shows last_seen " + shown
                            + " before last_login " + login);
                }
                if (shown < logout) {
                    fail("hidden vanished player lost a real logout: " + shown + " < " + logout);
                }
                // A hidden player must never be given away by a missing line either.
                if (login > 0 && shown <= 0) {
                    fail("hidden vanished player has no last_seen line while online");
                }
                checked++;
            }
        }
        System.out.println("   ok invariant holds over " + checked + " session shapes");

        // Nothing about a normal player may change.
        for (long login : logins) {
            for (long logout : logouts) {
                PlayerRecord any = record(login, logout);
                if (invoke(any, false) != logout) {
                    fail("a non-vanished player's last_seen was altered");
                }
            }
        }
        System.out.println("   ok non-vanished players are untouched");

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static PlayerRecord record(long lastLogin, long lastLogout) {
        return new PlayerRecord(UUID.randomUUID(), "Lovinoes", NOW - 1000 * HOUR, lastLogin, lastLogout);
    }

    private static void expect(String what, PlayerRecord player, boolean hidden, long expected) {
        long actual = invoke(player, hidden);
        if (actual != expected) {
            fail(what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static long invoke(PlayerRecord player, boolean hidden) {
        try {
            if (method == null) {
                method = PlayerInfoCommand.class.getDeclaredMethod(
                        "lastSeenFor", PlayerRecord.class, boolean.class);
                method.setAccessible(true);
            }
            return (long) method.invoke(null, player, hidden);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }
}
