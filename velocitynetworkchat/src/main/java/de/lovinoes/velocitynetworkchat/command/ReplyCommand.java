package de.lovinoes.velocitynetworkchat.command;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.lovinoes.velocitynetworkchat.PrivateMessageManager;
import de.lovinoes.networkutilitiescommon.chat.ChatColorParser;
import de.lovinoes.networkutilitiescommon.config.YamlConfig;

import java.util.Arrays;

public final class ReplyCommand implements SimpleCommand {

    private final PrivateMessageManager privateMessageManager;
    private final String usagePermission;
    private final YamlConfig messages;

    public ReplyCommand(PrivateMessageManager privateMessageManager, String usagePermission, YamlConfig messages) {
        this.privateMessageManager = privateMessageManager;
        this.usagePermission = usagePermission;
        this.messages = messages;
    }

    @Override
    public void execute(Invocation invocation) {
        if (!(invocation.source() instanceof Player sender)) {
            invocation.source().sendMessage(ChatColorParser.parse(messages.getString("commands.players-only", "")));
            return;
        }
        // Blank as well as absent: "/r " with nothing but spaces after it arrives as empty words.
        String message = String.join(" ", Arrays.asList(invocation.arguments()));
        if (message.isBlank()) {
            sender.sendMessage(ChatColorParser.parse(messages.getString("commands.reply-usage", "")));
            return;
        }
        privateMessageManager.reply(sender, message);
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(usagePermission);
    }
}
