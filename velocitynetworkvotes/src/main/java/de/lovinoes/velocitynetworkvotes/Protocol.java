package de.lovinoes.velocitynetworkvotes;

import de.lovinoes.velocitynetworkvotes.VoteDao.Reward;
import de.lovinoes.velocitynetworkvotes.VoteDao.Stats;
import de.lovinoes.velocitynetworkvotes.VoteDao.Top;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The wire format between this plugin and PaperNetworkVotes on each backend, whose copy is
 * de.lovinoes.papernetworkvotes.Protocol. The two must agree byte for byte.
 */
public final class Protocol {

    /** Pay this to the player whose connection it comes through. */
    public static final byte REWARD = 1;
    /** The numbers behind the placeholders. */
    public static final byte STATE = 2;
    /** The answer to REWARD: paid, now or before. */
    public static final byte PAID = 101;

    private Protocol() {
    }

    private interface Body {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] message(byte type, Body body) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeByte(type);
            body.write(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buffer.toByteArray();
    }

    public static byte[] reward(Reward reward) {
        return message(REWARD, out -> {
            out.writeLong(reward.id());
            out.writeUTF(reward.kind().name());
            out.writeInt(reward.amount());
        });
    }

    /** @param partyGoal 0 when there are no vote parties */
    public static byte[] state(int partyVotes, int partyGoal, List<Top> top, Map<UUID, Stats> players) {
        return message(STATE, out -> {
            out.writeInt(partyVotes);
            out.writeInt(partyGoal);
            out.writeInt(top.size());
            for (Top entry : top) {
                out.writeUTF(entry.username());
                out.writeInt(entry.votes());
            }
            out.writeInt(players.size());
            for (Map.Entry<UUID, Stats> player : players.entrySet()) {
                out.writeLong(player.getKey().getMostSignificantBits());
                out.writeLong(player.getKey().getLeastSignificantBits());
                out.writeInt(player.getValue().total());
                out.writeInt(player.getValue().month());
                out.writeInt(player.getValue().streak());
            }
        });
    }
}
