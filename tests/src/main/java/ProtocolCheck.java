import de.lovinoes.velocitynetworkchat.backend.Protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The backend writes with de.lovinoes.papernetworkchat.Protocol and the proxy reads with
 * de.lovinoes.velocitynetworkchat.backend.Protocol. These are two separate classes in two separate
 * plugins, so nothing but this checks that they agree.
 */
public final class ProtocolCheck {

    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        constantsAgree();
        showcaseRoundTrip();
        emptyHandAndPartial();
        oversizedJsonFallsBackToPlain();
        jsonBudget();
        nearbyRoundTrip();
        hostileInput();

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static void constantsAgree() {
        check("REQUEST_NEARBY", de.lovinoes.papernetworkchat.Protocol.REQUEST_NEARBY, Protocol.REQUEST_NEARBY);
        check("REQUEST_SHOWCASE", de.lovinoes.papernetworkchat.Protocol.REQUEST_SHOWCASE, Protocol.REQUEST_SHOWCASE);
        check("RESPONSE_NEARBY", de.lovinoes.papernetworkchat.Protocol.RESPONSE_NEARBY, Protocol.RESPONSE_NEARBY);
        check("RESPONSE_SHOWCASE", de.lovinoes.papernetworkchat.Protocol.RESPONSE_SHOWCASE, Protocol.RESPONSE_SHOWCASE);
        check("ITEM", de.lovinoes.papernetworkchat.Protocol.ITEM, Protocol.ITEM);
        check("INVENTORY", de.lovinoes.papernetworkchat.Protocol.INVENTORY, Protocol.INVENTORY);
        check("POSITION", de.lovinoes.papernetworkchat.Protocol.POSITION, Protocol.POSITION);
        check("HOTBAR", de.lovinoes.papernetworkchat.Protocol.HOTBAR, Protocol.HOTBAR);
        check("STORAGE", de.lovinoes.papernetworkchat.Protocol.STORAGE, Protocol.STORAGE);
        check("ARMOR", de.lovinoes.papernetworkchat.Protocol.ARMOR, Protocol.ARMOR);
        check("OFFHAND", de.lovinoes.papernetworkchat.Protocol.OFFHAND, Protocol.OFFHAND);
    }

    /** The request the proxy sends must be what the backend listener reads. */
    private static void showcaseRoundTrip() throws IOException {
        byte[] request = Protocol.request(Protocol.REQUEST_SHOWCASE, 42L, Protocol.ITEM | Protocol.POSITION);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(request))) {
            check("request type", in.readByte(), de.lovinoes.papernetworkchat.Protocol.REQUEST_SHOWCASE);
            check("request id", in.readLong(), 42L);
            check("request parts", in.readInt(), Protocol.ITEM | Protocol.POSITION);
        }

        var name = new de.lovinoes.papernetworkchat.Protocol.Line("{\"text\":\"HYAAAA !!!\"}", "HYAAAA !!!");
        var item = new de.lovinoes.papernetworkchat.Protocol.Item("minecraft:diamond_sword", 1, name,
                List.of(line("Forged in fire"), line("Second line")),
                List.of(line("Sharpness V")), 12, 1561, false);
        var entries = List.of(
                new de.lovinoes.papernetworkchat.Protocol.Entry(
                        de.lovinoes.papernetworkchat.Protocol.HOTBAR, "minecraft:stone", 64, line("Stone")),
                new de.lovinoes.papernetworkchat.Protocol.Entry(
                        de.lovinoes.papernetworkchat.Protocol.ARMOR, "minecraft:iron_helmet", 1, line("Iron Helmet")));
        var position = new de.lovinoes.papernetworkchat.Protocol.Position("world_nether", -120, 64, 33);

        int all = Protocol.ITEM | Protocol.INVENTORY | Protocol.POSITION;
        Protocol.Showcase read = readShowcase(de.lovinoes.papernetworkchat.Protocol.showcaseResponse(
                7L, all, item, entries, position), 7L);

        check("all parts answered", read.flags(), all);
        check("item material", read.held().material(), "minecraft:diamond_sword");
        check("item name json", read.held().name().json(), "{\"text\":\"HYAAAA !!!\"}");
        check("item name plain", read.held().name().plain(), "HYAAAA !!!");
        check("lore lines", read.held().lore().size(), 2);
        check("lore text", read.held().lore().get(1).plain(), "Second line");
        check("enchantments", read.held().enchantments().size(), 1);
        check("damage", read.held().damage(), 12);
        check("max damage", read.held().maxDamage(), 1561);
        check("unbreakable", read.held().unbreakable(), false);
        check("inventory entries", read.inventory().size(), 2);
        check("inventory group", read.inventory().get(1).group(), Protocol.ARMOR);
        check("inventory amount", read.inventory().get(0).amount(), 64);
        check("position world", read.position().world(), "world_nether");
        check("position x", read.position().x(), -120);
        check("position y", read.position().y(), 64);
        check("position z", read.position().z(), 33);
    }

    /** An empty hand is an answer, not a missing one, and only asked parts are present. */
    private static void emptyHandAndPartial() throws IOException {
        Protocol.Showcase read = readShowcase(de.lovinoes.papernetworkchat.Protocol.showcaseResponse(
                1L, Protocol.ITEM, null, List.of(), null), 1L);
        check("empty hand still answers the item part", read.answered(Protocol.ITEM), true);
        check("empty hand has no item", read.held() == null, true);
        check("unasked inventory is not answered", read.answered(Protocol.INVENTORY), false);
        check("unasked position is absent", read.position() == null, true);
    }

    private static void oversizedJsonFallsBackToPlain() throws IOException {
        String huge = "{\"text\":\"" + "x".repeat(10_000) + "\"}";
        String longPlain = "y".repeat(5_000);
        var name = new de.lovinoes.papernetworkchat.Protocol.Line(huge, longPlain);
        var item = new de.lovinoes.papernetworkchat.Protocol.Item("minecraft:stick", 1, name,
                List.of(), List.of(), 0, 0, false);
        Protocol.Showcase read = readShowcase(de.lovinoes.papernetworkchat.Protocol.showcaseResponse(
                2L, Protocol.ITEM, item, List.of(), null), 2L);
        check("oversized JSON is dropped", read.held().name().json(), "");
        check("plain text is kept, truncated", read.held().name().plain().length(),
                de.lovinoes.papernetworkchat.Protocol.MAX_PLAIN_CHARS);
    }

    /** Past the budget, lines keep their plain text but lose their JSON. */
    private static void jsonBudget() throws IOException {
        List<de.lovinoes.papernetworkchat.Protocol.Line> lore = new ArrayList<>();
        String bigLine = "{\"text\":\"" + "z".repeat(4_000) + "\"}";
        for (int i = 0; i < 30; i++) {
            lore.add(new de.lovinoes.papernetworkchat.Protocol.Line(bigLine, "line " + i));
        }
        var item = new de.lovinoes.papernetworkchat.Protocol.Item("minecraft:book", 1, line("Book"),
                lore, List.of(), 0, 0, false);
        byte[] bytes = de.lovinoes.papernetworkchat.Protocol.showcaseResponse(3L, Protocol.ITEM, item, List.of(), null);
        Protocol.Showcase read = readShowcase(bytes, 3L);

        check("lore is capped at the maximum", read.held().lore().size(),
                de.lovinoes.papernetworkchat.Protocol.MAX_LORE_LINES);
        long withJson = read.held().lore().stream().filter(l -> !l.json().isEmpty()).count();
        long withPlain = read.held().lore().stream().filter(l -> !l.plain().isEmpty()).count();
        check("every lore line keeps its plain text", withPlain, (long) de.lovinoes.papernetworkchat.Protocol.MAX_LORE_LINES);
        if (withJson >= de.lovinoes.papernetworkchat.Protocol.MAX_LORE_LINES) {
            fail("the JSON budget was not applied: " + withJson + " lines kept JSON");
        } else {
            System.out.println("   ok the JSON budget stops at " + withJson + " lines");
        }
        System.out.println("   ok response size " + bytes.length + " bytes");
        if (bytes.length > 64 * 1024) {
            fail("a worst-case item response is " + bytes.length + " bytes");
        }
    }

    private static void nearbyRoundTrip() throws IOException {
        List<UUID> players = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        byte[] bytes = de.lovinoes.papernetworkchat.Protocol.nearbyResponse(9L, players);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            check("nearby type", in.readByte(), Protocol.RESPONSE_NEARBY);
            check("nearby id", in.readLong(), 9L);
            check("nearby players", Protocol.readNearby(in), players);
        }
    }

    /** A backend is trusted, but a corrupt answer must fail cleanly rather than allocate what it claims. */
    private static void hostileInput() {
        rejects("a negative string length", out -> {
            out.writeInt(Protocol.ITEM);
            out.writeBoolean(true);
            out.writeInt(-1);
        });
        rejects("a two-gigabyte string", out -> {
            out.writeInt(Protocol.ITEM);
            out.writeBoolean(true);
            out.writeInt(Integer.MAX_VALUE);
        });
        rejects("a list claiming a million entries", out -> {
            out.writeInt(Protocol.INVENTORY);
            out.writeInt(1_000_000);
        });
        rejects("a truncated message", out -> {
            out.writeInt(Protocol.POSITION);
            out.writeInt(5);
            out.write(new byte[] {'w', 'o'});
        });
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes(out -> out.writeInt(Integer.MAX_VALUE))))) {
            Protocol.readNearby(in);
            fail("a nearby answer claiming two billion players was accepted");
        } catch (IOException expected) {
            System.out.println("   ok a nearby answer claiming two billion players is rejected");
        } catch (OutOfMemoryError e) {
            fail("a nearby answer claiming two billion players tried to allocate for them");
        }
    }

    private interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    private static void rejects(String what, Writer body) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes(body)))) {
            Protocol.readShowcase(in);
            fail(what + " was accepted");
        } catch (IOException expected) {
            System.out.println("   ok " + what + " is rejected");
        } catch (OutOfMemoryError | RuntimeException e) {
            fail(what + " failed the wrong way: " + e);
        }
    }

    private static byte[] bytes(Writer body) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            body.write(out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return buffer.toByteArray();
    }

    private static Protocol.Showcase readShowcase(byte[] bytes, long expectedId) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            check("response type", in.readByte(), Protocol.RESPONSE_SHOWCASE);
            check("response id", in.readLong(), expectedId);
            Protocol.Showcase read = Protocol.readShowcase(in);
            check("nothing left unread", in.available(), 0);
            return read;
        }
    }

    private static de.lovinoes.papernetworkchat.Protocol.Line line(String text) {
        return new de.lovinoes.papernetworkchat.Protocol.Line("{\"text\":\"" + text + "\"}", text);
    }

    private static void check(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            fail(what + ": expected " + expected + ", got " + actual);
        }
    }

    private static void fail(String detail) {
        failures++;
        System.out.println(" FAIL " + detail);
    }

    private ProtocolCheck() {
    }
}
