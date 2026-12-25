package de.lovinoes.papernetworkvotes;

import de.lovinoes.papernetworkvotes.Protocol.State;
import de.lovinoes.papernetworkvotes.Protocol.Stats;
import de.lovinoes.papernetworkvotes.Protocol.Top;
import org.bukkit.Bukkit;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The last numbers the proxy sent, answered from memory because a scoreboard may ask many times a
 * second.
 *
 * <pre>
 * total, month, streak                    the player's own
 * party_votes, party_goal, party_left     the vote party
 * top_1_name to top_10_name, top_1_votes  this month's best
 * </pre>
 */
public final class Placeholders {

    private static final Pattern TOP = Pattern.compile("top_([1-9]|10)_(name|votes)");

    private final Map<UUID, Stats> players = new ConcurrentHashMap<>();
    private volatile State state = new State(0, 0, List.of(), Map.of());

    void update(State newState) {
        state = newState;
        players.putAll(newState.players());
        players.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
    }

    /** @return null if there is no such placeholder, which leaves it as typed */
    public String get(UUID player, String name) {
        Matcher top = TOP.matcher(name);
        if (top.matches()) {
            int place = Integer.parseInt(top.group(1));
            boolean wantsName = top.group(2).equals("name");
            List<Top> entries = state.top();
            if (place > entries.size()) {
                return wantsName ? "-" : "0";
            }
            Top entry = entries.get(place - 1);
            return wantsName ? entry.username() : String.valueOf(entry.votes());
        }
        State now = state;
        Stats stats = player == null ? Stats.NONE : players.getOrDefault(player, Stats.NONE);
        return switch (name) {
            case "total" -> String.valueOf(stats.total());
            case "month" -> String.valueOf(stats.month());
            case "streak" -> String.valueOf(stats.streak());
            case "party_votes" -> String.valueOf(now.partyVotes());
            case "party_goal" -> String.valueOf(now.partyGoal());
            case "party_left" -> String.valueOf(Math.max(0, now.partyGoal() - now.partyVotes()));
            default -> null;
        };
    }
}
