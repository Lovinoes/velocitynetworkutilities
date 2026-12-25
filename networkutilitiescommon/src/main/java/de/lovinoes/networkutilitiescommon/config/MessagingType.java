package de.lovinoes.networkutilitiescommon.config;

public enum MessagingType {
    PLUGIN_MESSAGING,
    VALKEY,
    /** The same as VALKEY, which speaks Redis's protocol. */
    REDIS
}
