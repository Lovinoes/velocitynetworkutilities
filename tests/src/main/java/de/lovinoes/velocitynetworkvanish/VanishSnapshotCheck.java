package de.lovinoes.velocitynetworkvanish;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Drives the real VanishManager.snapshotOf.
 *
 * The property under test is what the backend infers from two consecutive snapshots. It treats
 * a snapshot as the whole truth and REVEALS anyone who was in the previous one and is missing
 * from the new one. So a vanished player must never drop out of the snapshot just by going
 * offline, or their own server is told to show them as they leave, and has forgotten they are
 * vanished by the time they come back.
 */
public final class VanishSnapshotCheck {

    private static final UUID STAFF = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID OTHER = UUID.fromString("61699b2e-d327-4a01-9f1e-0ea8c3f06bc6");

    private static int failures = 0;
    private static Method snapshotOf;

    public static void main(String[] args) {
        Set<UUID> vanished = new LinkedHashSet<>(Set.of(STAFF));
        Map<UUID, String> remembered = new LinkedHashMap<>();

        // Online and vanished.
        remembered.put(STAFF, "Lovinoes");
        Map<UUID, String> whileOnline = snapshot(vanished, online(STAFF, "Lovinoes"), remembered);
        expect("online vanished player is listed", whileOnline.get(STAFF), "Lovinoes");

        // The moment they disconnect. This is the snapshot that used to expose them.
        Map<UUID, String> whileOffline = snapshot(vanished, offline(), remembered);
        expect("offline vanished player is still listed", whileOffline.get(STAFF), "Lovinoes");

        // What the backend would do with those two snapshots in sequence.
        Set<UUID> revealed = revealedBy(whileOnline, whileOffline);
        if (!revealed.isEmpty()) {
            fail("disconnecting would reveal " + revealed + ", which is the leave flash");
        } else {
            System.out.println("   ok disconnecting reveals nobody");
        }

        // And on reconnect the backend already knows, so it can hide at join.
        if (!whileOffline.containsKey(STAFF)) {
            fail("the backend would not know the player is vanished when they rejoin");
        } else {
            System.out.println("   ok state survives the whole offline period");
        }

        // Unvanishing must still reveal, otherwise the fix would break the feature.
        Set<UUID> afterUnvanish = new LinkedHashSet<>();
        Map<UUID, String> unvanished = snapshot(afterUnvanish, online(STAFF, "Lovinoes"), Map.of());
        Set<UUID> revealedByUnvanish = revealedBy(whileOnline, unvanished);
        if (!revealedByUnvanish.equals(Set.of(STAFF))) {
            fail("unvanishing no longer reveals the player: " + revealedByUnvanish);
        } else {
            System.out.println("   ok unvanishing still reveals them");
        }

        // A name change while vanished must win over the remembered one.
        Map<UUID, String> renamed = snapshot(vanished, online(STAFF, "NewName"), remembered);
        expect("current name beats the remembered one", renamed.get(STAFF), "NewName");

        // Vanished in a past session, never seen by this proxy: nothing to list.
        Set<UUID> unknown = new LinkedHashSet<>(Set.of(OTHER));
        Map<UUID, String> noName = snapshot(unknown, offline(), Map.of());
        if (!noName.isEmpty()) {
            fail("a vanished player with no known name was listed as " + noName);
        } else {
            System.out.println("   ok unknown offline player is omitted");
        }

        // Repeated snapshots with no change must reveal nobody.
        if (!revealedBy(whileOffline, snapshot(vanished, offline(), remembered)).isEmpty()) {
            fail("an unchanged snapshot revealed somebody");
        } else {
            System.out.println("   ok repeated snapshots reveal nobody");
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** Exactly what VanishStateListener computes as noLongerVanished. */
    private static Set<UUID> revealedBy(Map<UUID, String> previous, Map<UUID, String> next) {
        Set<UUID> revealed = new LinkedHashSet<>(previous.keySet());
        revealed.removeAll(next.keySet());
        return revealed;
    }

    private static Function<UUID, String> online(UUID uuid, String name) {
        return candidate -> candidate.equals(uuid) ? name : null;
    }

    private static Function<UUID, String> offline() {
        return candidate -> null;
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, String> snapshot(Set<UUID> vanished, Function<UUID, String> onlineName,
                                               Map<UUID, String> remembered) {
        try {
            if (snapshotOf == null) {
                snapshotOf = VanishManager.class.getDeclaredMethod(
                        "snapshotOf", Set.class, Function.class, Map.class);
                snapshotOf.setAccessible(true);
            }
            return (Map<UUID, String>) snapshotOf.invoke(null, vanished, onlineName, remembered);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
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

    private VanishSnapshotCheck() {
    }
}
