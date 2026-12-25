package de.lovinoes.networkutilitiescommon.messaging;

import de.lovinoes.networkutilitiescommon.config.YamlConfig;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.RedisClient;

import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Cross-process pub/sub via Valkey, or Redis, whose protocol Valkey speaks. Works identically on
 * the Velocity proxy and Paper backends, used to synchronize state across multiple proxy
 * instances or between proxy and backend servers.
 *
 * With it down, this proxy goes on as if it were the only one: what it sends is dropped, nothing
 * waits for it, and the log says so once, and once more when it is back.
 */
public final class RedisMessagingProvider implements NetworkMessagingProvider {

    private static final System.Logger LOGGER = System.getLogger(RedisMessagingProvider.class.getName());
    private static final long RECONNECT_DELAY_MS = 5000;

    private final Map<String, List<MessageListener>> listeners = new ConcurrentHashMap<>();
    private final RedisClient redis;
    private final String channelPrefix;
    private final ExecutorService subscriberExecutor;
    /** One thread, so messages leave in the order they were sent and no command waits for the network. */
    private final ExecutorService publisherExecutor;
    private volatile JedisPubSub pubSub;
    private volatile boolean stopped;
    private volatile boolean down;

    public RedisMessagingProvider(YamlConfig config, String configRoot) {
        String host = config.getString(configRoot + ".host", "127.0.0.1");
        int port = config.getInt(configRoot + ".port", 6379);
        String password = config.getString(configRoot + ".password", "");
        int database = config.getInt(configRoot + ".database", 0);
        this.channelPrefix = config.getString(configRoot + ".channel-prefix", "vnu");

        ConnectionPoolConfig poolConfig = new ConnectionPoolConfig();
        poolConfig.setMaxTotal(8);
        this.redis = RedisClient.builder()
                .hostAndPort(host, port)
                .clientConfig(DefaultJedisClientConfig.builder()
                        .connectionTimeoutMillis(5000)
                        .socketTimeoutMillis(5000)
                        .password(password == null || password.isBlank() ? null : password)
                        .database(database)
                        .build())
                .poolConfig(poolConfig)
                .build();

        this.subscriberExecutor = singleThread("NetworkUtilities-Valkey-Subscriber");
        this.publisherExecutor = singleThread("NetworkUtilities-Valkey-Publisher");
    }

    private static ExecutorService singleThread(String name) {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void start() {
        pubSub = new JedisPubSub() {
            // onPMessage, not onMessage: the subscription below is by pattern, and Redis delivers
            // those as "pmessage", which Jedis hands to this method only. Overriding onMessage
            // instead compiles and subscribes fine, and then never receives anything.
            @Override
            public void onPSubscribe(String pattern, int subscribedChannels) {
                if (down) {
                    down = false;
                    LOGGER.log(Level.INFO, "Connected to Valkey again.");
                }
            }

            @Override
            public void onPMessage(String pattern, String channel, String message) {
                String prefix = channelPrefix + ".";
                if (!channel.startsWith(prefix)) {
                    return;
                }
                String topic = channel.substring(prefix.length());
                byte[] payload = message.getBytes(StandardCharsets.UTF_8);
                MessageListener.deliver(listeners.getOrDefault(topic, List.of()), topic, payload);
            }
        };
        subscriberExecutor.submit(this::subscribeLoop);
    }

    /**
     * psubscribe(...) blocks for as long as the subscription stays connected and returns
     * (or throws) the moment it drops. Without a loop here, a single network blip would kill
     * cross-proxy sync silently and permanently until the proxy restarts.
     */
    private void subscribeLoop() {
        while (!stopped) {
            try {
                redis.psubscribe(pubSub, channelPrefix + ".*");
            } catch (RuntimeException e) {
                if (stopped) {
                    return;
                }
                reportDown(e);
                sleepBeforeReconnect();
            }
        }
    }

    /** Once, however often it is tried again, or a proxy left without Valkey would fill its log. */
    private void reportDown(RuntimeException cause) {
        if (!down) {
            down = true;
            LOGGER.log(Level.WARNING, "Valkey is not reachable. This proxy goes on without the others and keeps "
                    + "trying every " + RECONNECT_DELAY_MS / 1000 + " seconds. With only one proxy, set "
                    + "messaging.provider to PLUGIN_MESSAGING instead: " + cause);
        }
    }

    private void sleepBeforeReconnect() {
        try {
            Thread.sleep(RECONNECT_DELAY_MS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Never throws. This runs while the proxy shuts down, and whatever comes after it there, such
     * as closing the database, still has to happen.
     */
    @Override
    public void stop() {
        // Before unsubscribing, so the loop sees it when psubscribe returns and does not
        // subscribe all over again.
        stopped = true;
        JedisPubSub subscription = pubSub;
        if (subscription != null) {
            try {
                subscription.punsubscribe();
            } catch (RuntimeException e) {
                // Not subscribed at this moment: Valkey is down, or the loop is between two
                // attempts. There is nothing to unsubscribe from, which is what was wanted.
            }
        }
        subscriberExecutor.shutdownNow();
        publisherExecutor.shutdown();
        try {
            // What was sent just before stopping still has to leave.
            publisherExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            redis.close();
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not close the Valkey connections cleanly.", e);
        }
        listeners.clear();
    }

    /**
     * Best effort, like the subscription, and never on the caller's thread: a command that wants
     * to tell the other proxies must neither fail nor wait because Valkey does not answer.
     */
    @Override
    public void publish(String topic, byte[] payload) {
        // Known to be down: trying anyway would only pile up messages that each wait to fail.
        if (down || stopped) {
            return;
        }
        try {
            publisherExecutor.execute(() -> {
                try {
                    redis.publish(channelPrefix + "." + topic, new String(payload, StandardCharsets.UTF_8));
                } catch (RuntimeException e) {
                    LOGGER.log(Level.WARNING, "Could not send '" + topic + "' to Valkey; other proxies will not hear of it: " + e);
                }
            });
        } catch (RejectedExecutionException e) {
            // Stopping right now, and so is everything that would have cared.
        }
    }

    /**
     * The add happens inside compute so it is atomic with the map entry. Adding to the list
     * returned by computeIfAbsent instead would race with unsubscribe dropping that same list
     * once it emptied, and the listener would land in a list nothing reads any more.
     */
    @Override
    public void subscribe(String topic, MessageListener listener) {
        listeners.compute(topic, (key, current) -> {
            List<MessageListener> list = current != null ? current : new CopyOnWriteArrayList<>();
            list.add(listener);
            return list;
        });
    }

    /**
     * Must tolerate a topic that is no longer there. stop() clears every topic, and the plugins
     * that depend on this one usually unsubscribe after it has stopped. The old
     * getOrDefault(topic, List.of()).remove(...) then called remove on an immutable list, which
     * throws even when there is nothing to remove.
     *
     * A topic left with no listeners is dropped, so the map does not keep empty lists forever.
     */
    @Override
    public void unsubscribe(String topic, MessageListener listener) {
        listeners.computeIfPresent(topic, (key, current) -> {
            current.remove(listener);
            return current.isEmpty() ? null : current;
        });
    }
}
