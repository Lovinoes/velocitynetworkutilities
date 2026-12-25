import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import de.lovinoes.velocitynetworkchat.ChannelManager;
import de.lovinoes.velocitynetworkchat.ChatChannel;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Who may READ a channel, which used to be nobody's business: the permission only decided who
 * could write, and every message went to the whole network. Staff chat was readable by every
 * player online.
 */
public final class ChannelCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.copy(Path.of("velocitynetworkchat", "src", "main", "resources", "config.yml"),
                dir.resolve("config.yml"), StandardCopyOption.REPLACE_EXISTING);

        ClassLoader none = new URLClassLoader(new URL[0], null);
        ChannelManager channels = new ChannelManager(YamlConfig.load(dir, "config.yml", none),
                language(dir, none));

        // The whole point: staff chat must not be readable by everyone.
        ChatChannel staff = channels.byKey("STAFF").orElseThrow();
        if (staff.readPermission().isEmpty()) {
            fail("STAFF is readable by everyone, which is the bug this exists to stop");
        } else {
            System.out.println("   ok STAFF needs " + staff.readPermission() + " to read");
        }
        if (!staff.readPermission().equals(staff.permission())) {
            fail("STAFF read and write permissions disagree unexpectedly");
        }

        // The public ones stay public, or the network goes quiet.
        for (String key : new String[] {"LOCAL", "NEAR", "GLOBAL"}) {
            ChatChannel channel = channels.byKey(key).orElseThrow();
            if (!channel.readPermission().isEmpty()) {
                fail(key + " is no longer publicly readable: " + channel.readPermission());
            } else {
                System.out.println("   ok " + key + " stays readable by everyone");
            }
            if (channel.permission().isEmpty()) {
                fail(key + " lost its write permission");
            }
        }

        checkDefaulting(dir, none);
        renderFormats(channels);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    /** A channel added without thinking about reading must be private, not accidentally public. */
    private static void checkDefaulting(Path dir, ClassLoader none) throws Exception {
        Path file = dir.resolve("defaults.yml");
        Files.writeString(file, """
                default-channel: OPEN
                channels:
                  OPEN:
                    format: "<message>"
                    permission: ""
                    scope: NETWORK
                  SECRET:
                    format: "<message>"
                    permission: "some.permission"
                    scope: NETWORK
                  EXPLICIT:
                    format: "<message>"
                    permission: "some.permission"
                    read-permission: ""
                    scope: NETWORK
                  BADSCOPE:
                    format: "<message>"
                    permission: ""
                    scope: "SRVER"
                """, StandardCharsets.UTF_8);

        ChannelManager channels = new ChannelManager(YamlConfig.load(dir, "defaults.yml", none),
                language(dir, none));

        expect("no permission at all stays open",
                channels.byKey("OPEN").orElseThrow().readPermission(), "");
        expect("a restricted channel is restricted both ways by default",
                channels.byKey("SECRET").orElseThrow().readPermission(), "some.permission");
        expect("an explicit empty read-permission opens it up",
                channels.byKey("EXPLICIT").orElseThrow().readPermission(), "");
        expect("a misspelled scope falls back instead of throwing",
                channels.byKey("BADSCOPE").orElseThrow().scope(), ChatChannel.ChannelScope.NETWORK);
    }

    private static YamlConfig language(Path dir, ClassLoader none) throws Exception {
        Files.copy(Path.of("velocitynetworkchat", "src", "main", "resources", "languages", "en-us.yml"),
                dir.resolve("en.yml"), StandardCopyOption.REPLACE_EXISTING);
        return YamlConfig.load(dir, "en.yml", none);
    }

    /** The formats have to actually render, and carry colour. */
    private static void renderFormats(ChannelManager channels) {
        for (ChatChannel channel : channels.channels().values()) {
            var rendered = ChatColorParser.parse(channel.format(),
                    Placeholder.unparsed("player", "Lovinoes"),
                    Placeholder.unparsed("server", "survival"),
                    Placeholder.unparsed("message", "hallo"),
                    Placeholder.unparsed("vault_prefix", ""));
            String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
            if (plain.contains("<") && plain.contains(">")) {
                fail(channel.key() + " has unparsed tags: " + plain);
                continue;
            }
            if (!GsonComponentSerializer.gson().serialize(rendered).contains("color")) {
                fail(channel.key() + " renders with no colour");
                continue;
            }
            System.out.println("   ok " + channel.key() + " -> " + plain);
        }
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            fail(what + ": expected [" + expected + "], got [" + actual + "]");
        } else {
            System.out.println("   ok " + what);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private ChannelCheck() {
    }
}
