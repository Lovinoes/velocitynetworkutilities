import de.lovinoes.networkutilitiescommon.messaging.MessageListener;
import de.lovinoes.velocitynetworkutilities.messaging.PluginMessagingProvider;

import java.util.concurrent.atomic.AtomicInteger;

/** The shutdown order from the crash report, and the subscribe/unsubscribe cycle around it. */
public final class ShutdownCheck {

    private static int failures = 0;

    public static void main(String[] args) {
        // Exactly the reported order: the core module stops first, then moderation unsubscribes.
        PluginMessagingProvider provider = new PluginMessagingProvider();
        MessageListener listener = (topic, payload) -> { };
        provider.subscribe("moderation:mute", listener);
        provider.stop();
        run("unsubscribe after stop() does not throw",
                () -> provider.unsubscribe("moderation:mute", listener));

        // A topic nobody ever subscribed to.
        run("unsubscribe from an unknown topic does not throw",
                () -> new PluginMessagingProvider().unsubscribe("never", listener));

        // Unsubscribing twice.
        PluginMessagingProvider twice = new PluginMessagingProvider();
        twice.subscribe("t", listener);
        run("unsubscribing twice does not throw", () -> {
            twice.unsubscribe("t", listener);
            twice.unsubscribe("t", listener);
        });

        // The emptied topic is dropped; subscribing again must still receive messages.
        PluginMessagingProvider cycle = new PluginMessagingProvider();
        AtomicInteger received = new AtomicInteger();
        MessageListener counting = (topic, payload) -> received.incrementAndGet();
        cycle.subscribe("t", counting);
        cycle.unsubscribe("t", counting);
        cycle.publish("t", new byte[0]);
        if (received.get() != 0) {
            fail("an unsubscribed listener still received a message");
        }
        cycle.subscribe("t", counting);
        cycle.publish("t", new byte[0]);
        if (received.get() != 1) {
            fail("re-subscribing after the topic emptied did not receive, got " + received.get());
        } else {
            System.out.println("   ok re-subscribing after the topic emptied still receives");
        }

        // Removing one listener must not affect the other on the same topic.
        PluginMessagingProvider shared = new PluginMessagingProvider();
        AtomicInteger kept = new AtomicInteger();
        MessageListener stays = (topic, payload) -> kept.incrementAndGet();
        shared.subscribe("t", stays);
        shared.subscribe("t", listener);
        shared.unsubscribe("t", listener);
        shared.publish("t", new byte[0]);
        if (kept.get() != 1) {
            fail("removing one listener removed the other too");
        } else {
            System.out.println("   ok removing one listener leaves the other subscribed");
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void run(String what, Runnable action) {
        try {
            action.run();
            System.out.println("   ok " + what);
        } catch (RuntimeException e) {
            fail(what + ": " + e);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private ShutdownCheck() {
    }
}
