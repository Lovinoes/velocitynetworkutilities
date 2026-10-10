package de.lovinoes.velocitynetworkchat;

import de.lovinoes.networkutilitiescommon.config.YamlConfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

public final class ChannelManager {

    private static final System.Logger LOGGER = System.getLogger(ChannelManager.class.getName());

    private final Map<String, ChatChannel> channels = new LinkedHashMap<>();
    private final Map<UUID, String> activeChannel = new ConcurrentHashMap<>();
    private final String defaultChannelKey;

    /**
     * @param messages the language file, which holds each channel's display name and the format
     *                 its messages are written in. Those are the parts a translator changes; the
     *                 permissions, triggers, scope and range stay in config.yml because they are
     *                 the same whatever language the server speaks.
     */
    public ChannelManager(YamlConfig config, YamlConfig messages) {
        Map<?, ?> channelsSection = config.getSection("channels");
        for (Map.Entry<?, ?> entry : channelsSection.entrySet()) {
            String key = String.valueOf(entry.getKey());
            // Channels are written by the operator, so one that is not a section, a channel
            // name followed by a bare value for instance, is skipped rather than allowed to
            // stop every other channel from loading.
            if (!(entry.getValue() instanceof Map<?, ?> section)) {
                LOGGER.log(System.Logger.Level.WARNING,
                        "Channel {0} is not a section with permission, scope and so on; skipping it.", key);
                continue;
            }
            Map<String, Object> definition = new LinkedHashMap<>();
            section.forEach((name, value) -> definition.put(String.valueOf(name), value));
            String upper = key.toUpperCase(Locale.ROOT);
            channels.put(upper, new ChatChannel(
                    upper,
                    wording(messages, upper, key, "display-name", key),
                    wording(messages, upper, key, "format", "<player>: <message>"),
                    text(definition.get("permission")),
                    readPermissionOf(definition),
                    triggers(definition.get("command-triggers")),
                    text(definition.get("prefix-trigger")),
                    scopeOf(key, definition.get("scope") != null ? definition.get("scope") : "NETWORK"),
                    definition.get("distance") instanceof Number n ? n.intValue() : 0
            ));
        }

        // "@" starts a mention, so a channel claiming it as a prefix trigger would capture every
        // message beginning with one: staff would see "@name hello" as staff chat, and everyone
        // else would have the message denied for lack of permission. The trigger is dropped
        // rather than obeyed, because silently eating chat is the worse failure.
        channels.replaceAll((key, channel) -> {
            if (!"@".equals(channel.prefixTrigger())) {
                return channel;
            }
            LOGGER.log(System.Logger.Level.WARNING,
                    "Channel {0} uses \"@\" as its prefix-trigger, which collides with @name mentions. "
                            + "The trigger has been disabled; use another character such as \"#\" and restart.",
                    key);
            return channel.withoutPrefixTrigger();
        });

        if (channels.isEmpty()) {
            throw new IllegalStateException(
                    "VelocityNetworkChat has no channels configured under 'channels:' in config.yml. "
                            + "Chat cannot function with zero channels; add at least one before restarting.");
        }

        String configuredDefault = config.getString("default-channel", "GLOBAL").trim().toUpperCase(Locale.ROOT);
        if (channels.containsKey(configuredDefault)) {
            this.defaultChannelKey = configuredDefault;
        } else {
            this.defaultChannelKey = channels.keySet().iterator().next();
            LOGGER.log(System.Logger.Level.WARNING,
                    "default-channel '{0}' does not match any configured channel; falling back to '{1}'.",
                    configuredDefault, defaultChannelKey);
        }
    }

    /**
     * Who may read the channel. Absent means "the same people who may write into it", which is
     * the safe way round: a new channel added to a config without thinking about reading is
     * private, not accidentally public. Set it to "" to let everyone read a channel only some
     * may write into, which is what an ordinary public channel is.
     */
    private static String readPermissionOf(Map<String, Object> definition) {
        Object configured = definition.get("read-permission");
        return configured != null ? text(configured) : text(definition.get("permission"));
    }

    /**
     * An option as text. One written with nothing after the colon parses as null, which has to
     * mean "nothing" here: turned into the word "null" it would be a permission nobody holds.
     */
    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * A channel's wording from the language file, under its name in capitals as the shipped
     * channels are written, or failing that exactly as the operator wrote it in config.yml.
     */
    private static String wording(YamlConfig messages, String upper, String key, String option, String fallback) {
        return messages.getString("channels." + upper + "." + option,
                messages.getString("channels." + key + "." + option, fallback));
    }

    /**
     * NETWORK is the safe fallback for a misspelled scope: it delivers the message to everyone
     * rather than to nobody, and it needs no backend plugin to work. Throwing here would stop
     * the whole chat plugin loading over one typo in one channel.
     */
    private static ChatChannel.ChannelScope scopeOf(String channelKey, Object raw) {
        String text = String.valueOf(raw).trim();
        for (ChatChannel.ChannelScope scope : ChatChannel.ChannelScope.values()) {
            if (scope.name().equalsIgnoreCase(text)) {
                return scope;
            }
        }
        LOGGER.log(System.Logger.Level.WARNING,
                "Channel {0} has scope {1}, which is not NETWORK or SERVER. Using NETWORK.",
                channelKey, text);
        return ChatChannel.ChannelScope.NETWORK;
    }

    /**
     * Each trigger as text, without a leading slash and in lower case, which is how the proxy
     * knows commands. Turned into strings rather than cast: a trigger written as a number
     * parses as one, and the cast would only fail later, where the command is registered.
     */
    private static List<String> triggers(Object raw) {
        List<String> triggers = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object element : list) {
                if (element == null) {
                    continue;
                }
                String trigger = String.valueOf(element).trim().toLowerCase(Locale.ROOT);
                if (trigger.startsWith("/")) {
                    trigger = trigger.substring(1);
                }
                if (!trigger.isEmpty() && !trigger.contains(" ")) {
                    triggers.add(trigger);
                }
            }
        }
        return List.copyOf(triggers);
    }

    public Optional<ChatChannel> byKey(String key) {
        return Optional.ofNullable(channels.get(key.toUpperCase(Locale.ROOT)));
    }

    public Optional<ChatChannel> byCommandTrigger(String label) {
        return channels.values().stream()
                .filter(channel -> channel.commandTriggers().contains(label.toLowerCase(Locale.ROOT)))
                .findFirst();
    }

    /**
     * The channel a message's prefix routes it into, among only the channels the sender may
     * write in. For anyone else the prefix is not a trigger at all, just the first character of
     * an ordinary message: a player without staff permission who types "#hello" says "#hello" in
     * their own channel, and learns nothing about a channel they cannot use. A prefix with
     * nothing after it is ordinary text too, since it cannot be a message for the channel.
     */
    public Optional<ChatChannel> byPrefixTrigger(String message, Predicate<ChatChannel> mayWrite) {
        return channels.values().stream()
                .filter(channel -> !channel.prefixTrigger().isEmpty()
                        && message.startsWith(channel.prefixTrigger())
                        && !message.substring(channel.prefixTrigger().length()).isBlank())
                .filter(mayWrite)
                .findFirst();
    }

    public ChatChannel activeChannel(UUID playerId) {
        String key = activeChannel.getOrDefault(playerId, defaultChannelKey);
        return channels.getOrDefault(key, channels.get(defaultChannelKey));
    }

    public void setActiveChannel(UUID playerId, String key) {
        activeChannel.put(playerId, key.toUpperCase(Locale.ROOT));
    }

    public void clearActiveChannel(UUID playerId) {
        activeChannel.remove(playerId);
    }

    public Map<String, ChatChannel> channels() {
        return channels;
    }
}
