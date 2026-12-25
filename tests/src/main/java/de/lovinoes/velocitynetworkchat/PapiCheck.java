package de.lovinoes.velocitynetworkchat;

import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** PlaceholderAPI values keep their colours but can never become clicks or break out of a tag. */
public final class PapiCheck {

    private static int failures = 0;

    public static void main(String[] args) {
        String format = "%luckperms_prefix%<gray>%player_nick%</gray>: <message> <color:%my_color%>x</color> %player_nick%";
        Map<String, CompletableFuture<String>> values = Map.of(
                "%luckperms_prefix%", CompletableFuture.completedFuture("&c[Admin] "),
                "%player_nick%", CompletableFuture.completedFuture("<click:run_command:/op Evil>Bob</click>"),
                "%my_color%", CompletableFuture.completedFuture("#ff0000'><click:run_command:/op Evil>"));

        PlaceholderResolver.Resolved resolved = PlaceholderResolver.assemble(format, values);
        System.out.println("   format: " + resolved.format());
        Component rendered = ChatColorParser.parse(resolved.format(), resolved.placeholders());
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        System.out.println("   text:   " + plain);

        expect("no click anywhere", hasClick(rendered), false);
        expect("the nickname shows as typed text", plain.contains("<click:run_command:/op Evil>Bob</click>"), true);
        expect("the prefix keeps its colour", hasColor(rendered, NamedTextColor.RED), true);
        expect("the value inside a tag cannot close it", resolved.format().contains("<color:#ff0000click:run_command:/op Evil>"),
                true);
        expect("each occurrence gets its own tag", resolved.placeholders().length, 3);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    private static boolean hasClick(Component component) {
        return component.clickEvent() != null || component.children().stream().anyMatch(PapiCheck::hasClick);
    }

    private static boolean hasColor(Component component, NamedTextColor color) {
        return color.equals(component.color()) || component.children().stream().anyMatch(c -> hasColor(c, color));
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private PapiCheck() {
    }
}
