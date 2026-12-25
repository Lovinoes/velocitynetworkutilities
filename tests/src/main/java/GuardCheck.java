import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.messages.ChannelMessageSink;
import com.velocitypowered.api.proxy.messages.ChannelMessageSource;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import de.lovinoes.velocitynetworkutilities.util.ChannelGuard;

/** Messages on our channels must never be forwarded; everybody else's must be left alone. */
public final class GuardCheck {

    private static int failures = 0;

    public static void main(String[] args) {
        ChannelGuard guard = new ChannelGuard(MinecraftChannelIdentifier.from("network:vanish"));
        ChannelMessageSource source = new ChannelMessageSource() { };
        // Never called here, so any answer does.
        ChannelMessageSink sink = (ChannelMessageSink) java.lang.reflect.Proxy.newProxyInstance(
                GuardCheck.class.getClassLoader(), new Class<?>[] {ChannelMessageSink.class},
                (proxy, method, arguments) -> method.getReturnType() == boolean.class ? true : null);

        // A forged vanish snapshot, as a modified client would send it.
        PluginMessageEvent forged = new PluginMessageEvent(source, sink,
                MinecraftChannelIdentifier.from("network:vanish"), new byte[] {0, 0, 0, 0});
        guard.onPluginMessage(forged);
        expect("a message on our channel is dropped", forged.getResult().isAllowed(), false);

        // The identifier is compared by name, so a separately built instance still matches.
        PluginMessageEvent sameName = new PluginMessageEvent(source, sink,
                MinecraftChannelIdentifier.create("network", "vanish"), new byte[0]);
        guard.onPluginMessage(sameName);
        expect("an equal identifier built another way is dropped", sameName.getResult().isAllowed(), false);

        // Other plugins' traffic must pass untouched, or the guard breaks things like BungeeCord.
        for (String other : new String[] {"bungeecord:main", "minecraft:brand", "network:chat", "network:vanish2"}) {
            PluginMessageEvent unrelated = new PluginMessageEvent(source, sink,
                    MinecraftChannelIdentifier.from(other), new byte[0]);
            guard.onPluginMessage(unrelated);
            expect(other + " is left to forward", unrelated.getResult().isAllowed(), true);
        }

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void expect(String what, boolean actual, boolean expected) {
        if (actual != expected) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private GuardCheck() {
    }
}
