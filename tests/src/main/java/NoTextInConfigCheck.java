import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * No config.yml may hold text a translator would need to change.
 *
 * The split between settings and wording is easy to state and easy to drift away from: one new
 * message added to config.yml because that is where its neighbours are, and it is untranslatable
 * from then on without anybody noticing. Anything that looks like a message, meaning it carries
 * MiniMessage formatting, belongs in languages/ instead.
 */
public final class NoTextInConfigCheck {

    private static final List<String> PLUGINS = List.of(
            "velocitynetworkchat", "velocitynetworkmoderation", "velocitynetworkvanish",
            "velocitynetworkplayerinfo", "velocitynetworkutilities", "playeruuidcachevelocity",
            "papernetworkchat", "papernetworkvanish", "velocitynetworkvotes",
            "papernetworkvotes");

    /**
     * Sound keys and channel identifiers are settings that happen to contain a colon or a dot,
     * not messages. Nothing here carries formatting, which is the actual test.
     */
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        for (String plugin : PLUGINS) {
            Path config = Path.of(plugin, "src", "main", "resources", "config.yml");
            if (!Files.isRegularFile(config)) {
                continue;
            }
            Map<String, Object> root;
            try (InputStream in = Files.newInputStream(config)) {
                Object loaded = new Yaml().load(in);
                root = loaded instanceof Map ? cast(loaded) : new LinkedHashMap<>();
            }

            List<String> offenders = new ArrayList<>();
            for (Map.Entry<String, Object> entry : flatten(root).entrySet()) {
                for (String value : valuesOf(entry.getValue())) {
                    if (looksLikeAMessage(value)) {
                        offenders.add(entry.getKey() + " = " + value);
                    }
                }
            }

            if (offenders.isEmpty()) {
                System.out.println("   ok " + plugin + ": config.yml holds settings only");
            } else {
                for (String offender : offenders) {
                    fail(plugin + ": config.yml still holds wording -> " + offender);
                }
            }
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /**
     * Formatting is the giveaway. A permission node, a table name or a command name never
     * carries a MiniMessage tag; a line shown to a player almost always does.
     */
    private static boolean looksLikeAMessage(String value) {
        return value.contains("</") || value.contains("<gray>") || value.contains("<dark_")
                || value.contains("<green>") || value.contains("<red>") || value.contains("<white>")
                || value.contains("<yellow>") || value.contains("<gradient:") || value.contains("<#");
    }

    private static List<String> valuesOf(Object value) {
        List<String> values = new ArrayList<>();
        if (value instanceof String text) {
            values.add(text);
        } else if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String text) {
                    values.add(text);
                }
            }
        }
        return values;
    }

    private static Map<String, Object> flatten(Map<String, Object> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        flatten("", map, out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void flatten(String prefix, Map<String, Object> map, Map<String, Object> out) {
        // <?, ?>, since a key may be a number, such as a streak of 3 days.
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = prefix.isEmpty() ? String.valueOf(entry.getKey()) : prefix + "." + entry.getKey();
            if (entry.getValue() instanceof Map<?, ?> child) {
                flatten(key, (Map<String, Object>) child, out);
            } else {
                out.put(key, entry.getValue());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object loaded) {
        return (Map<String, Object>) loaded;
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private NoTextInConfigCheck() {
    }
}
