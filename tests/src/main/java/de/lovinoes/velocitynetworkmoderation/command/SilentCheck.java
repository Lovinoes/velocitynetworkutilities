package de.lovinoes.velocitynetworkmoderation.command;

import java.lang.reflect.Method;
import java.util.List;

/**
 * The silent flag and the tab completion positions.
 *
 * Both are the kind of thing that looks right and is off by one: a flag left in the reason, or a
 * duration offered in a position where it would silently become part of the reason instead.
 */
public final class SilentCheck {

    private static final String FLAG = "-s";
    private static final List<String> DURATIONS = List.of("10m", "1d", "7d", "perm");

    private static int failures = 0;
    private static Method strip;
    private static Method suggest;

    public static void main(String[] args) {
        // The flag is found wherever it sits, and never survives into the words.
        expectStrip("no flag", new String[] {"Notch", "7d", "griefing"},
                false, List.of("Notch", "7d", "griefing"));
        expectStrip("flag last", new String[] {"Notch", "7d", "griefing", "-s"},
                true, List.of("Notch", "7d", "griefing"));
        expectStrip("flag after the name", new String[] {"Notch", "-s", "7d", "griefing"},
                true, List.of("Notch", "7d", "griefing"));
        expectStrip("flag before everything", new String[] {"-s", "Notch", "7d", "griefing"},
                true, List.of("Notch", "7d", "griefing"));
        expectStrip("flag in mixed case", new String[] {"Notch", "-S", "griefing"},
                true, List.of("Notch", "griefing"));
        expectStrip("flag alone", new String[] {"-s"}, true, List.of());
        // Velocity leaves an empty final word after a trailing space.
        expectStrip("trailing space", new String[] {"Notch", ""}, false, List.of("Notch"));
        expectStrip("trailing space after flag", new String[] {"Notch", "-s", ""},
                true, List.of("Notch"));
        expectStrip("nothing typed", new String[] {}, false, List.of());
        // A word that merely starts with the flag is a reason, not the flag.
        expectStrip("lookalike word", new String[] {"Notch", "-spam"},
                false, List.of("Notch", "-spam"));
        // Turning the feature off must leave the word alone entirely.
        expectStripWith("flag disabled", new String[] {"Notch", "-s"}, "",
                false, List.of("Notch", "-s"));

        // Completion positions. The last element is always the word being typed.
        expectSuggest("duration position offers durations",
                new String[] {"Notch", ""}, true, List.of("10m", "1d", "7d", "perm", "-s"));
        expectSuggest("duration position filters on what is typed",
                new String[] {"Notch", "7"}, true, List.of("7d"));
        expectSuggest("reason position offers only the flag",
                new String[] {"Notch", "7d", ""}, true, List.of("-s"));
        expectSuggest("a non temporal command never offers durations",
                new String[] {"Notch", ""}, false, List.of("-s"));
        expectSuggest("the flag is not offered twice",
                new String[] {"Notch", "-s", "7d", ""}, true, List.of());
        expectSuggest("the flag typed early does not shift the duration position",
                new String[] {"Notch", "-s", ""}, true, List.of("10m", "1d", "7d", "perm"));
        expectSuggest("partial flag completes",
                new String[] {"Notch", "7d", "-"}, true, List.of("-s"));

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void expectStrip(String what, String[] args, boolean silent, List<String> words) {
        expectStripWith(what, args, FLAG, silent, words);
    }

    private static void expectStripWith(String what, String[] args, String flag,
                                         boolean silent, List<String> words) {
        try {
            if (strip == null) {
                strip = PunishCommand.class.getDeclaredMethod("stripSilentFlag", String[].class, String.class);
                strip.setAccessible(true);
            }
            Object parsed = strip.invoke(null, args, flag);
            Method wordsAccessor = parsed.getClass().getDeclaredMethod("words");
            Method silentAccessor = parsed.getClass().getDeclaredMethod("silent");
            wordsAccessor.setAccessible(true);
            silentAccessor.setAccessible(true);

            Object actualWords = wordsAccessor.invoke(parsed);
            boolean actualSilent = (boolean) silentAccessor.invoke(parsed);
            if (!words.equals(actualWords) || silent != actualSilent) {
                fail(what + ": expected " + words + " silent=" + silent
                        + ", got " + actualWords + " silent=" + actualSilent);
            } else {
                System.out.println("   ok " + what);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void expectSuggest(String what, String[] args, boolean temporal, List<String> expected) {
        try {
            if (suggest == null) {
                suggest = PunishCommand.class.getDeclaredMethod("suggestionsAfterName",
                        String[].class, boolean.class, List.class, String.class);
                suggest.setAccessible(true);
            }
            List<String> actual = (List<String>) suggest.invoke(null, args, temporal, DURATIONS, FLAG);
            if (!expected.equals(actual)) {
                fail(what + ": expected " + expected + ", got " + actual);
            } else {
                System.out.println("   ok " + what + " -> " + actual);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private SilentCheck() {
    }
}
