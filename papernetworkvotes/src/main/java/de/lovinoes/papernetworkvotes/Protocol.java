package de.lovinoes.papernetworkvotes;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The wire format between this plugin and VelocityNetworkVotes on the proxy, whose copy is
 * de.lovinoes.velocitynetworkvotes.Protocol. The two must agree byte for byte.
 */
public final class Protocol {

    public static final String CHANNEL = "network:votes";

    /** Pay this to the player whose connection it comes through. */
    public static final byte REWARD = 1;
    /** The numbers behind the placeholders. */
    public static final byte STATE = 2;
    /** The answer to REWARD: paid, now or before. */
    public static final byte PAID = 101;

    /** @param amount for a streak how many days it is now, otherwise 1 */
    public record Reward(long id, String kind, int amount) {
    }

    public record Top(String username, int votes) {
    }

    public record Stats(int total, int month, int streak) {
        public static final Stats NONE = new Stats(0, 0, 0);
    }

    /** @param players those on this server, or some of them if there are very many */
    public record State(int partyVotes, int partyGoal, List<Top> top, Map<UUID, Stats> players) {
    }

    private Protocol() {
    }

    public static Reward readReward(DataInputStream in) throws IOException {
        return new Reward(in.readLong(), in.readUTF(), in.readInt());
    }

    public static State readState(DataInputStream in) throws IOException {
        int partyVotes = in.readInt();
        int partyGoal = in.readInt();
        List<Top> top = new ArrayList<>();
        for (int i = in.readInt(); i > 0; i--) {
            top.add(new Top(in.readUTF(), in.readInt()));
        }
        Map<UUID, Stats> players = new HashMap<>();
        for (int i = in.readInt(); i > 0; i--) {
            players.put(new UUID(in.readLong(), in.readLong()), new Stats(in.readInt(), in.readInt(), in.readInt()));
        }
        return new State(partyVotes, partyGoal, top, players);
    }

    public static byte[] paid(long rewardId) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeByte(PAID);
        out.writeLong(rewardId);
        return buffer.toByteArray();
    }
}
