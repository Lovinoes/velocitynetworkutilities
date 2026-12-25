package de.lovinoes.velocitynetworkvotes;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Listens for vote sites, in both versions of the Votifier protocol.
 *
 * This port is open to the whole internet, so everything about a connection is limited: how many
 * there are at once, how long one may take and how much it may send. Whatever it sends is only
 * believed once the key or the token has proved where it comes from.
 */
public final class VoteReceiver {

    /** Records a vote. Throwing means it was not stored, and the site is told to try again. */
    public interface Handler {
        void accept(Vote vote) throws Exception;
    }

    private static final int MAX_CONNECTIONS = 32;
    /** So that one address cannot take every place and keep the vote sites out. */
    private static final int MAX_PER_ADDRESS = 4;
    private static final int TIMEOUT_MILLIS = 5000;
    private static final short V2_MAGIC = 0x733A;
    private static final int V2_MAX_LENGTH = 1024;
    private static final int V1_LENGTH = 256;
    private static final long WARNING_GAP_MILLIS = 10_000;

    private final VoteKeys keys;
    private final boolean v1Enabled;
    private final Handler handler;
    private final Logger logger;
    private final Semaphore connections = new Semaphore(MAX_CONNECTIONS);
    private final Map<InetAddress, Integer> perAddress = new ConcurrentHashMap<>();
    private volatile ServerSocket server;
    private volatile long lastWarning;

    public VoteReceiver(VoteKeys keys, boolean v1Enabled, Handler handler, Logger logger) {
        this.keys = keys;
        this.v1Enabled = v1Enabled;
        this.handler = handler;
        this.logger = logger;
    }

    /** @return the port it listens on, which is the given one unless that was 0 */
    public int start(String host, int port) throws IOException {
        ServerSocket socket = new ServerSocket();
        try {
            socket.bind(new InetSocketAddress(host, port));
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
        server = socket;
        Thread.ofVirtual().name("votes-accept").start(() -> acceptLoop(socket));
        return socket.getLocalPort();
    }

    public void stop() {
        ServerSocket socket = server;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException e) {
                logger.warn("Could not close the vote port cleanly.", e);
            }
        }
    }

    private void acceptLoop(ServerSocket socket) {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                InetAddress address = client.getInetAddress();
                if (!enter(address)) {
                    client.close();
                    continue;
                }
                Thread.ofVirtual().name("votes-connection").start(() -> {
                    try (client) {
                        serve(client);
                    } catch (IOException e) {
                        // Gone in the middle of it. A site that still has a vote comes back.
                    } finally {
                        leave(address);
                    }
                });
            } catch (IOException e) {
                if (!socket.isClosed()) {
                    warn("Could not accept a vote connection: " + e.getMessage());
                }
            }
        }
    }

    private boolean enter(InetAddress address) {
        if (!connections.tryAcquire()) {
            return false;
        }
        if (perAddress.merge(address, 1, Integer::sum) > MAX_PER_ADDRESS) {
            leave(address);
            return false;
        }
        return true;
    }

    private void leave(InetAddress address) {
        perAddress.computeIfPresent(address, (key, open) -> open > 1 ? open - 1 : null);
        connections.release();
    }

    private void serve(Socket client) throws IOException {
        String challenge = VoteKeys.randomText();
        send(client, "VOTIFIER 2 " + challenge + "\n");
        DataInputStream in = new DataInputStream(new TimedInput(client));

        short first;
        try {
            first = in.readShort();
        } catch (EOFException | SocketTimeoutException e) {
            // Something that only looked whether the port is open. Nothing to report.
            return;
        }

        boolean v2 = first == V2_MAGIC;
        try {
            Vote vote = v2 ? readV2(in, challenge) : readV1(in, first);
            handler.accept(vote);
        } catch (Exception e) {
            warn("A vote from " + client.getInetAddress().getHostAddress() + " was not accepted: " + e.getMessage());
            if (v2) {
                JsonObject error = new JsonObject();
                error.addProperty("status", "error");
                error.addProperty("cause", e.getClass().getSimpleName());
                error.addProperty("error", String.valueOf(e.getMessage()));
                send(client, error + "\r\n");
            }
            return;
        }
        if (v2) {
            send(client, "{\"status\":\"ok\"}\r\n");
        }
    }

    /** 256 bytes encrypted with the public key: VOTE, service, player, address and time, a line each. */
    private Vote readV1(DataInputStream in, short first) throws IOException, GeneralSecurityException {
        if (!v1Enabled) {
            throw new IOException("the old protocol is switched off (listener.v1-enabled)");
        }
        byte[] block = new byte[V1_LENGTH];
        block[0] = (byte) (first >> 8);
        block[1] = (byte) first;
        in.readFully(block, 2, V1_LENGTH - 2);

        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.DECRYPT_MODE, keys.privateKey());
        String[] lines;
        try {
            lines = new String(cipher.doFinal(block), StandardCharsets.UTF_8).split("\n");
        } catch (GeneralSecurityException e) {
            throw new IOException("it was not made with our public key");
        }
        if (lines.length < 3 || !lines[0].equals("VOTE")) {
            throw new IOException("it does not contain a vote");
        }
        return new Vote(lines[1], lines[2]);
    }

    /** JSON holding the vote as text and a signature of that text, made with the token. */
    private Vote readV2(DataInputStream in, String challenge) throws IOException, GeneralSecurityException {
        int length = in.readUnsignedShort();
        if (length > V2_MAX_LENGTH) {
            throw new IOException("it claims to be " + length + " bytes long");
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        try {
            JsonObject message = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            String payload = message.get("payload").getAsString();

            // Before anything in it is looked at. In constant time, so guessing gets no hints.
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keys.token().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            if (!MessageDigest.isEqual(expected, Base64.getDecoder().decode(message.get("signature").getAsString()))) {
                throw new IOException("it was not signed with our token");
            }

            JsonObject vote = JsonParser.parseString(payload).getAsJsonObject();
            // Ours, and new for each connection, so a recorded vote cannot be sent again.
            if (!challenge.equals(vote.get("challenge").getAsString())) {
                throw new IOException("it answers another challenge");
            }
            return new Vote(vote.get("serviceName").getAsString(), vote.get("username").getAsString());
        } catch (RuntimeException e) {
            // Not JSON, something missing, or not Base64.
            throw new IOException("it is malformed");
        }
    }

    private static void send(Socket client, String text) throws IOException {
        client.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
        client.getOutputStream().flush();
    }

    /** Anyone can send rubbish as often as they like, and must not be able to fill the log with it. */
    private void warn(String message) {
        long now = System.currentTimeMillis();
        if (now - lastWarning >= WARNING_GAP_MILLIS) {
            lastWarning = now;
            logger.warn(message);
        }
    }

    /** Limits the whole conversation, not each read, or one byte every four seconds would do. */
    private static final class TimedInput extends FilterInputStream {

        private final Socket socket;
        private final long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;

        TimedInput(Socket socket) throws IOException {
            super(socket.getInputStream());
            this.socket = socket;
        }

        private InputStream timed() throws IOException {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                throw new SocketTimeoutException("it took too long");
            }
            socket.setSoTimeout((int) left);
            return in;
        }

        @Override
        public int read() throws IOException {
            return timed().read();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            return timed().read(buffer, offset, length);
        }
    }
}
