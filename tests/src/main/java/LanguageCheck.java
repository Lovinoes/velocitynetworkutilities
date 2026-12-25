import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Every shipped language file, for every plugin.
 *
 * The property that matters most is that the languages of one plugin hold exactly the same keys.
 * A key present in one and missing from another is a message that silently disappears the moment
 * somebody switches language, and nothing else would catch it.
 */
public final class LanguageCheck {

    private static final List<String> PLUGINS = List.of(
            "velocitynetworkchat", "velocitynetworkmoderation",
            "velocitynetworkvanish", "velocitynetworkplayerinfo", "velocitynetworkvotes");
    private static final List<String> LANGUAGES = List.of("en-us", "de-de", "de-de-mixed");

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Map<String, Map<String, Map<String, Object>>> loaded = new LinkedHashMap<>();

        for (String plugin : PLUGINS) {
            Map<String, Map<String, Object>> byLanguage = new LinkedHashMap<>();
            for (String language : LANGUAGES) {
                Path file = Path.of(plugin, "src", "main", "resources", "languages", language + ".yml");
                if (!Files.isRegularFile(file)) {
                    fail(plugin + " does not ship " + language);
                    continue;
                }
                Map<String, Object> parsed;
                try (InputStream in = Files.newInputStream(file)) {
                    parsed = cast(new Yaml().load(in));
                } catch (RuntimeException e) {
                    fail(plugin + "/" + language + " does not parse: " + e.getClass().getSimpleName());
                    continue;
                }
                byLanguage.put(language, parsed);
            }
            loaded.put(plugin, byLanguage);
            System.out.println("== " + plugin + ": " + byLanguage.keySet());
            checkSameKeys(plugin, byLanguage);
            checkRenders(plugin, byLanguage);
        }

        checkVanishMatchesPlayerInfo(loaded);
        checkNoEmptyMessages(loaded);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** Switching language must never lose a message. */
    private static void checkSameKeys(String plugin, Map<String, Map<String, Object>> byLanguage) {
        if (byLanguage.size() < 2) {
            return;
        }
        String reference = byLanguage.keySet().iterator().next();
        Set<String> expected = flatten(byLanguage.get(reference));
        for (Map.Entry<String, Map<String, Object>> entry : byLanguage.entrySet()) {
            Set<String> actual = flatten(entry.getValue());
            Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(actual);
            Set<String> extra = new TreeSet<>(actual);
            extra.removeAll(expected);
            if (!missing.isEmpty()) {
                fail(plugin + "/" + entry.getKey() + " is missing " + missing);
            }
            if (!extra.isEmpty()) {
                fail(plugin + "/" + entry.getKey() + " has keys " + reference + " does not: " + extra);
            }
        }
        System.out.println("   ok all " + byLanguage.size() + " languages hold the same "
                + expected.size() + " keys");
    }

    /** Every string has to render, with no tag left sitting in the output as text. */
    private static void checkRenders(String plugin, Map<String, Map<String, Object>> byLanguage) {
        int checked = 0;
        for (Map.Entry<String, Map<String, Object>> entry : byLanguage.entrySet()) {
            for (String value : strings(entry.getValue())) {
                if (value.indexOf('<') < 0 && value.indexOf('&') < 0) {
                    continue;
                }
                String plain = PlainTextComponentSerializer.plainText()
                        .serialize(ChatColorParser.parse(value));
                for (String tag : new String[] {"<gray>", "<dark_", "<green>", "<red>", "<white>",
                        "<yellow>", "<gradient", "<#"}) {
                    if (plain.contains(tag)) {
                        fail(plugin + "/" + entry.getKey() + " has an unparsed tag: " + plain);
                        break;
                    }
                }
                checked++;
            }
        }
        System.out.println("   ok " + checked + " strings render");
    }

    /**
     * A vanished player's fake leave has to be indistinguishable from a real one, so the two
     * plugins must word it identically, language by language.
     */
    private static void checkVanishMatchesPlayerInfo(Map<String, Map<String, Map<String, Object>>> loaded) {
        System.out.println("== vanish fake join/leave matches playerinfo broadcasts");
        Map<String, Map<String, Object>> vanish = loaded.get("velocitynetworkvanish");
        Map<String, Map<String, Object>> info = loaded.get("velocitynetworkplayerinfo");
        for (String language : LANGUAGES) {
            if (!vanish.containsKey(language) || !info.containsKey(language)) {
                continue;
            }
            String fakeJoin = value(vanish.get(language), "messages.fake-join");
            String fakeLeave = value(vanish.get(language), "messages.fake-leave");
            String join = value(info.get(language), "broadcast.join");
            String leave = value(info.get(language), "broadcast.leave");
            if (!java.util.Objects.equals(fakeJoin, join)) {
                fail(language + ": fake-join [" + fakeJoin + "] does not match broadcast.join [" + join + "]");
            } else if (!java.util.Objects.equals(fakeLeave, leave)) {
                fail(language + ": fake-leave [" + fakeLeave + "] does not match broadcast.leave [" + leave + "]");
            } else {
                System.out.println("   ok " + language + " -> " + join);
            }
        }
    }

    /** A message that is accidentally empty shows as nothing at all, which reads as broken. */
    private static void checkNoEmptyMessages(Map<String, Map<String, Map<String, Object>>> loaded) {
        System.out.println("== no accidentally empty messages");
        int empty = 0;
        for (Map.Entry<String, Map<String, Map<String, Object>>> plugin : loaded.entrySet()) {
            for (Map.Entry<String, Map<String, Object>> language : plugin.getValue().entrySet()) {
                Map<String, Object> flat = flatValues(language.getValue());
                for (Map.Entry<String, Object> entry : flat.entrySet()) {
                    // Blank lines inside a screen block are deliberate spacing.
                    if (entry.getValue() instanceof String text && text.isBlank()
                            && !entry.getKey().startsWith("screens.")
                            // Empty on purpose: "" means the token stays as typed, and that the player is
                            // not told, as the comments beside them say.
                            && !entry.getKey().equals("showcase.unavailable")
                            && !entry.getKey().equals("filter.censored")) {
                        fail(plugin.getKey() + "/" + language.getKey() + ": "
                                + entry.getKey() + " is empty");
                        empty++;
                    }
                }
            }
        }
        if (empty == 0) {
            System.out.println("   ok every message has content");
        }
    }

    private static String value(Map<String, Object> root, String path) {
        Object current = root;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current instanceof String text ? text : null;
    }

    private static Set<String> flatten(Map<String, Object> map) {
        return flatValues(map).keySet();
    }

    private static Map<String, Object> flatValues(Map<String, Object> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        flatten("", map, out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void flatten(String prefix, Map<String, Object> map, Map<String, Object> out) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            if (entry.getValue() instanceof Map<?, ?> child) {
                flatten(key, (Map<String, Object>) child, out);
            } else if (entry.getValue() instanceof List<?> list) {
                // A list is one setting; its entries are lines of it, not separate keys.
                out.put(key, list.isEmpty() ? "" : list);
            } else {
                out.put(key, entry.getValue());
            }
        }
    }

    private static List<String> strings(Map<String, Object> map) {
        List<String> values = new ArrayList<>();
        for (Object value : flatValues(map).values()) {
            if (value instanceof String text) {
                values.add(text);
            } else if (value instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof String text) {
                        values.add(text);
                    }
                }
            }
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object loaded) {
        return loaded instanceof Map ? (Map<String, Object>) loaded : new LinkedHashMap<>();
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private LanguageCheck() {
    }

    static {
        new LinkedHashSet<String>();
    }
}
