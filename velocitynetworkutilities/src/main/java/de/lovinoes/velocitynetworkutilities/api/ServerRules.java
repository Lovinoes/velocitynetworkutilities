package de.lovinoes.velocitynetworkutilities.api;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What is switched off on which backend server, from {@code servers} in the core config, so that a
 * minigame can have its own chat while the rest of the network keeps ours.
 *
 * Bans, mutes and vanish are deliberately not here. A mute that ends on another server is no
 * mute, and vanish that ends there gives staff away.
 */
public final class ServerRules {

    public enum Feature {
        CHAT, SHOWCASE, ANTI_SPAM, FILTER, JOIN_MESSAGES, VOTE_MESSAGES;

        /** As written in config.yml, such as "join-messages". */
        public String configName() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    public static final ServerRules NONE = new ServerRules(List.of());

    private record Rule(Pattern server, Set<Feature> off, Set<String> backendCommands) {
    }

    private final List<Rule> rules;

    private ServerRules(List<Rule> rules) {
        this.rules = rules;
    }

    /** Anything written wrongly is named in the log and left out, never a reason not to start. */
    public static ServerRules read(YamlConfig config, ProxyServer proxyServer, Logger logger) {
        List<Rule> rules = new ArrayList<>();
        Map<?, ?> servers = config.getSection("servers");
        for (Map.Entry<?, ?> entry : servers.entrySet()) {
            String name = String.valueOf(entry.getKey()).strip();
            if (!(entry.getValue() instanceof Map<?, ?> section)) {
                logger.warn("servers.{} has to contain disable or backend-commands; skipping it.", name);
                continue;
            }
            if (!name.contains("*") && proxyServer.getServer(name).isEmpty()) {
                logger.warn("servers.{}: there is no server with this name in velocity.toml.", name);
            }
            Set<Feature> off = EnumSet.noneOf(Feature.class);
            for (String written : words(section.get("disable"))) {
                Feature feature = featureNamed(written);
                if (feature == null) {
                    logger.warn("servers.{}.disable: '{}' is not one of {}.", name, written,
                            java.util.Arrays.stream(Feature.values()).map(Feature::configName).toList());
                } else {
                    off.add(feature);
                }
            }
            Set<String> commands = new HashSet<>();
            for (String command : words(section.get("backend-commands"))) {
                commands.add(command.startsWith("/") ? command.substring(1) : command);
            }
            rules.add(new Rule(wildcard(name), off, commands));
        }
        return new ServerRules(List.copyOf(rules));
    }

    private static Feature featureNamed(String written) {
        for (Feature feature : Feature.values()) {
            if (feature.configName().equals(written)) {
                return feature;
            }
        }
        return null;
    }

    /** A list, or a single word, which is the obvious way to write just one. */
    private static List<String> words(Object value) {
        List<?> list = value instanceof List<?> many ? many : value == null ? List.of() : List.of(value);
        return list.stream()
                .map(word -> String.valueOf(word).strip().toLowerCase(Locale.ROOT))
                .filter(word -> !word.isEmpty())
                .toList();
    }

    private static Pattern wildcard(String name) {
        String[] parts = name.split("\\*", -1);
        List<String> quoted = new ArrayList<>();
        for (String part : parts) {
            quoted.add(Pattern.quote(part));
        }
        return Pattern.compile(String.join(".*", quoted), Pattern.CASE_INSENSITIVE);
    }

    /** Whether this is switched off on the server the player is on. Never while they are on none. */
    public boolean isOff(Player player, Feature feature) {
        return matching(player).stream().anyMatch(rule -> rule.off().contains(feature));
    }

    /** Whether the server the player is on wants this command for itself. */
    public boolean isBackendCommand(Player player, String command) {
        return matching(player).stream().anyMatch(rule -> rule.backendCommands().contains(command));
    }

    /** Every rule for the player's server, since "*" and its own name may both apply. */
    private List<Rule> matching(Player player) {
        if (rules.isEmpty()) {
            return List.of();
        }
        String server = player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse(null);
        return server == null ? List.of() : rules.stream().filter(rule -> rule.server().matcher(server).matches()).toList();
    }
}
