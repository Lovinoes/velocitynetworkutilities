import de.lovinoes.networkutilitiescommon.config.Language;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A real upgrade, per plugin: take the config that shipped two versions ago, start the plugin the
 * way it starts, and check the operator ends up with something that works.
 *
 * This is the closest thing to a boot test without a proxy. It exercises the migration, the
 * language chooser, the resource copy and the reads the plugin actually performs.
 */
public final class UpgradeCheck {

    private record Plugin(String module, List<String> requiredConfigKeys, List<String> requiredMessageKeys) {
    }

    private static final List<Plugin> PLUGINS = List.of(
            new Plugin("velocitynetworkchat",
                    List.of("language", "default-channel", "chat.color-permission", "messaging.channel",
                            "mentions.table", "player-actions.command",
                            "private-message.permission", "channels.STAFF.permission"),
                    List.of("no-channel-permission", "mentions.highlight-format", "mentions.messages.sound-enabled",
                            "private-message.outgoing-format", "private-message.not-found-format")),
            new Plugin("velocitynetworkmoderation",
                    List.of("language", "tables.punishments", "date-format", "silent-flag",
                            "permissions.ban", "permissions.see-silent", "commands.ban.name"),
                    List.of("commands.ban.usage", "commands.ban.success", "words.permanent",
                            "words.duration-phrase", "broadcast.ban", "errors.player-not-found")),
            new Plugin("velocitynetworkvanish",
                    List.of("language", "table.name", "broadcast-channel", "permission.vanish",
                            "sound.vanish.key"),
                    List.of("messages.vanish-enabled", "messages.fake-join", "messages.target-not-found")),
            new Plugin("velocitynetworkplayerinfo",
                    List.of("language", "date-format", "permission.use"),
                    List.of("broadcast.join", "pinfo.status.online", "pinfo.not-found",
                            "pinfo.copy-uuid-tooltip")));

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[0]);
        Path oldConfigs = Path.of(args[1]);

        for (Plugin plugin : PLUGINS) {
            System.out.println("== " + plugin.module());
            Path dataDir = work.resolve(plugin.module());
            Files.createDirectories(dataDir);

            Path old = oldConfigs.resolve(plugin.module() + ".yml");
            if (Files.isRegularFile(old)) {
                Files.copy(old, dataDir.resolve("config.yml"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                System.out.println("   starting from the previously shipped config");
            }

            // The plugin's own resources, and only those, exactly as its jar would provide.
            ClassLoader own = new URLClassLoader(new URL[] {
                    Path.of(plugin.module(), "build", "resources", "main").toUri().toURL()}, null);

            YamlConfig config = YamlConfig.load(dataDir, "config.yml", own);
            YamlConfig messages = Language.load(dataDir, config, own);

            for (String key : plugin.requiredConfigKeys()) {
                if (config.getString(key, "").isBlank() && config.getStringList(key).isEmpty()) {
                    fail(plugin.module() + ": config is missing " + key + " after the upgrade");
                }
            }
            for (String key : plugin.requiredMessageKeys()) {
                if (messages.getString(key, "").isBlank() && messages.getStringList(key).isEmpty()) {
                    fail(plugin.module() + ": messages are missing " + key + " after the upgrade");
                }
            }

            // The language file must have been written where the operator can edit it.
            String language = config.getString("language", "");
            Path languageFile = dataDir.resolve("languages/" + language + ".yml");
            if (!Files.isRegularFile(languageFile)) {
                fail(plugin.module() + ": no language file was created at languages/" + language + ".yml");
            } else {
                System.out.println("   ok languages/" + language + ".yml created, config and messages complete");
            }

            // Starting a second time must be a no-op, the way a restart is.
            String configBefore = Files.readString(dataDir.resolve("config.yml"));
            String messagesBefore = Files.readString(languageFile);
            YamlConfig.load(dataDir, "config.yml", own);
            Language.load(dataDir, config, own);
            if (!Files.readString(dataDir.resolve("config.yml")).equals(configBefore)) {
                fail(plugin.module() + ": a restart rewrote config.yml");
            } else if (!Files.readString(languageFile).equals(messagesBefore)) {
                fail(plugin.module() + ": a restart rewrote the language file");
            } else {
                System.out.println("   ok a restart changes nothing");
            }
        }

        checkLanguageSwitching(work);
        checkBadLanguageFallsBack(work);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** Switching language has to actually switch it, and write the new file. */
    private static void checkLanguageSwitching(Path work) throws Exception {
        System.out.println("== switching language");
        Path dataDir = work.resolve("switching");
        Files.createDirectories(dataDir);
        ClassLoader own = new URLClassLoader(new URL[] {
                Path.of("velocitynetworkmoderation", "build", "resources", "main").toUri().toURL()}, null);

        Files.writeString(dataDir.resolve("config.yml"), "language: en-us\n");
        YamlConfig config = YamlConfig.load(dataDir, "config.yml", own);
        YamlConfig messages = Language.load(dataDir, config, own);
        String english = messages.getString("errors.player-not-found", "");
        if (!english.contains("No player named")) {
            fail("en-us did not give the English message: " + english);
        } else {
            System.out.println("   ok en-us -> " + english);
        }

        Files.writeString(dataDir.resolve("config.yml"), "language: de-de\n");
        config = YamlConfig.load(dataDir, "config.yml", own);
        messages = Language.load(dataDir, config, own);
        String german = messages.getString("errors.player-not-found", "");
        if (!german.contains("Es wurde kein Spieler")) {
            fail("de-de did not give the German message: " + german);
        } else {
            System.out.println("   ok de-de -> " + german);
        }
        if (!Files.isRegularFile(dataDir.resolve("languages/de-de.yml"))) {
            fail("switching language did not write the new language file");
        }
        if (!Files.isRegularFile(dataDir.resolve("languages/en-us.yml"))) {
            fail("switching language deleted the old language file");
        } else {
            System.out.println("   ok both files are kept, so switching back costs nothing");
        }
    }

    /** A language that does not exist must not stop the plugin, and must say so. */
    private static void checkBadLanguageFallsBack(Path work) throws Exception {
        System.out.println("== a bad language falls back");
        ClassLoader own = new URLClassLoader(new URL[] {
                Path.of("velocitynetworkvanish", "build", "resources", "main").toUri().toURL()}, null);

        for (String bad : new String[] {"klingon", "../../etc/passwd", "", "de", "DE-DE", "fr-fr"}) {
            Path dataDir = work.resolve("bad-" + Math.abs(bad.hashCode()));
            Files.createDirectories(dataDir);
            Files.writeString(dataDir.resolve("config.yml"), "language: \"" + bad + "\"\n");
            try {
                YamlConfig config = YamlConfig.load(dataDir, "config.yml", own);
                YamlConfig messages = Language.load(dataDir, config, own);
                if (messages.getString("messages.vanish-enabled", "").isBlank()) {
                    fail("language [" + bad + "] produced no messages at all");
                }
                // Nothing may be written outside the plugin's own languages folder.
                if (Files.exists(dataDir.resolve("..").resolve("etc"))) {
                    fail("language [" + bad + "] escaped the data directory");
                }
            } catch (RuntimeException e) {
                fail("language [" + bad + "] threw instead of falling back: " + e);
            }
        }
        System.out.println("   ok 6 bad language values all fell back safely");
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private UpgradeCheck() {
    }
}
