import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/** Player input gets colours but never clicks, hovers or insertions; § codes work in config text. */
public final class ParserCheck {

    private static int failures = 0;

    public static void main(String[] args) {
        Component evil = ChatColorParser.parseUntrusted("<click:run_command:/op Evil>free diamonds</click>");
        expect("a click tag stays as text", plain(evil), "<click:run_command:/op Evil>free diamonds</click>");
        expect("and makes no click", hasEvent(evil), false);
        expect("hover tags stay as text", hasEvent(ChatColorParser.parseUntrusted("<hover:show_text:x>hi</hover>")), false);
        expect("insertion tags stay as text", hasEvent(ChatColorParser.parseUntrusted("<insert:/op me>hi</insert>")), false);

        expect("MiniMessage colours work", colorOf(ChatColorParser.parseUntrusted("<red>hi")), NamedTextColor.RED);
        expect("& colours work", colorOf(ChatColorParser.parseUntrusted("&ahi")), NamedTextColor.GREEN);
        expect("bold works", ChatColorParser.parseUntrusted("<bold>hi").children().isEmpty()
                ? ChatColorParser.parseUntrusted("<bold>hi").hasDecoration(TextDecoration.BOLD)
                : ChatColorParser.parseUntrusted("<bold>hi").children().get(0).hasDecoration(TextDecoration.BOLD), true);
        expect("gradients work", plain(ChatColorParser.parseUntrusted("<gradient:red:blue>hi</gradient>")), "hi");
        expect("a lone < is fine", plain(ChatColorParser.parseUntrusted("i <3 you")), "i <3 you");

        expect("config text still gets clicks", hasEvent(ChatColorParser.parse("<click:run_command:/spawn>x</click>")), true);
        expect("§ colours work in config text", colorOf(ChatColorParser.parse("§c[Admin]")), NamedTextColor.RED);
        expect("§ hex works", plain(ChatColorParser.parse("§#ff0000x")), "x");
        expect("a lone § is left alone", plain(ChatColorParser.parse("a § b")), "a § b");

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static boolean hasEvent(Component component) {
        if (component.clickEvent() != null || component.hoverEvent() != null || component.insertion() != null) {
            return true;
        }
        return component.children().stream().anyMatch(ParserCheck::hasEvent);
    }

    private static Object colorOf(Component component) {
        if (component.color() != null) {
            return component.color();
        }
        for (Component child : component.children()) {
            Object color = colorOf(child);
            if (color != null) {
                return color;
            }
        }
        return null;
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private ParserCheck() {
    }
}
