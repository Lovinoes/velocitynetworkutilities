import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.lovinoes.velocitynetworkvotes.Vote;
import de.lovinoes.velocitynetworkvotes.VoteKeys;
import de.lovinoes.velocitynetworkvotes.VoteReceiver;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The vote port, spoken to over a real socket the way vote sites do, and the way attackers do. */
public final class VoteReceiverCheck {

    private static final List<Vote> VOTES = new CopyOnWriteArrayList<>();
    private static volatile boolean databaseDown;
    private static int port;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]).resolve("keys");
        VoteKeys keys = VoteKeys.load(dir);
        PublicKey publicKey = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(
                Base64.getDecoder().decode(Files.readString(dir.resolve("public.key")))));
        Fakes.expect("the same keys after a restart", VoteKeys.load(dir), keys);
        Fakes.expect("a token nobody guesses", keys.token().length() >= 24, true);

        VoteReceiver receiver = receiver(keys, true);
        port = receiver.start("127.0.0.1", 0);

        System.out.println("== v2");
        Fakes.expect("a signed vote", status(v2(keys.token(), null, "site.example", "Steve")), "ok");
        Fakes.expect("arrives", VOTES, List.of(new Vote("site.example", "Steve")));
        Fakes.expect("the wrong token", status(v2("guess", null, "site.example", "Steve")), "error");
        Fakes.expect("an older challenge, so a recorded vote", status(v2(keys.token(), "old", "s", "Steve")), "error");
        databaseDown = true;
        Fakes.expect("not stored: the site is told, and comes back", status(v2(keys.token(), null, "s", "Steve")), "error");
        databaseDown = false;
        Fakes.expect("nothing that looks like JSON", status(raw(frame("hello".getBytes(StandardCharsets.UTF_8)))), "error");
        Fakes.expect("JSON without a vote", status(raw(frame("{}".getBytes(StandardCharsets.UTF_8)))), "error");
        Fakes.expect("nested too deep", status(raw(frame("[".repeat(1024).getBytes(StandardCharsets.UTF_8)))), "error");
        Fakes.expect("more than allowed is not even read", status(raw(new byte[] {0x73, 0x3A, (byte) 0xFF, (byte) 0xFF})), "error");
        Fakes.expect("none of these counted", VOTES.size(), 1);

        System.out.println("== v1");
        VOTES.clear();
        raw(v1(publicKey, "VOTE\nold.example\nAlex\n1.2.3.4\n1700000000\n"));
        Fakes.waitUntil(() -> !VOTES.isEmpty());
        Fakes.expect("arrives", VOTES, List.of(new Vote("old.example", "Alex")));
        raw(new byte[256]);
        raw(v1(publicKey, "SOMETHING\nelse\nhere\n"));
        raw(v1(publicKey, "VOTE\nshort"));
        raw(java.util.Arrays.copyOf(v1(publicKey, "VOTE\na\nb\nc\nd\n"), 100));
        Fakes.expect("rubbish and half a vote do not", VOTES.size(), 1);

        System.out.println("== text from outside");
        Vote rude = new Vote("a\nb\u001b[31m" + "x".repeat(500), " Steve\r\n");
        Fakes.expect("no line breaks or colours, and not endless", rude.service().equals("ab[31m" + "x".repeat(58)), true);
        Fakes.expect("trimmed", rude.username(), "Steve");

        System.out.println("== too many, too slow");
        List<Socket> idle = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            idle.add(idleFrom("127.0.0.2"));
        }
        Fakes.expect("a fifth from the same address is turned away", greeting("127.0.0.2"), "");
        Fakes.expect("while the vote sites still get through", greeting().startsWith("VOTIFIER 2 "), true);
        Thread.sleep(200);
        for (int i = 0; i < 28; i++) {
            idle.add(idleFrom("127.0.0." + (3 + i / 4)));
        }
        Fakes.expect("and the 33rd is turned away wherever it comes from", greeting(), "");
        long start = System.nanoTime();
        Thread drip = Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    idle.getFirst().getOutputStream().write(1);
                    Thread.sleep(500);
                }
            } catch (IOException | InterruptedException e) {
                // Thrown out, as wanted.
            }
        });
        while (greeting().isEmpty() && System.nanoTime() - start < 15_000_000_000L) {
            Thread.sleep(100);
        }
        long seconds = (System.nanoTime() - start) / 1_000_000_000L;
        Fakes.expect("they are gone after five seconds, not later", seconds >= 3 && seconds <= 7, true);
        drip.join(8000);
        Fakes.expect("and so is one that keeps sending a byte now and then", drip.isAlive(), false);
        for (Socket socket : idle) {
            socket.close();
        }
        Fakes.expect("votes work again", status(v2(keys.token(), null, "s", "Steve")), "ok");

        receiver.stop();
        VoteReceiver v2Only = receiver(keys, false);
        port = v2Only.start("127.0.0.1", 0);
        VOTES.clear();
        raw(v1(publicKey, "VOTE\nold.example\nAlex\n1.2.3.4\n1700000000\n"));
        Fakes.expect("v2 still works with v1 off", status(v2(keys.token(), null, "s", "Steve")), "ok");
        Fakes.expect("and v1 does not", VOTES.size(), 1);
        v2Only.stop();

        Files.writeString(dir.resolve("token.txt"), "\n");
        String refused = "";
        try {
            VoteKeys.load(dir);
        } catch (IOException e) {
            refused = e.getMessage();
        }
        Fakes.expect("an empty token is refused", refused.contains("is empty"), true);
        Fakes.finish();
    }

    private static VoteReceiver receiver(VoteKeys keys, boolean v1Enabled) {
        return new VoteReceiver(keys, v1Enabled, vote -> {
            if (databaseDown) {
                throw new IllegalStateException("database down");
            }
            VOTES.add(vote);
        }, LoggerFactory.getLogger("test"));
    }

    private static Socket idleFrom(String address) throws IOException {
        Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port, InetAddress.getByName(address), 0);
        socket.getInputStream().read();
        return socket;
    }

    private static String greeting() throws IOException {
        return greeting("127.0.0.1");
    }

    private static String greeting(String address) throws IOException {
        try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port, InetAddress.getByName(address), 0)) {
            socket.setSoTimeout(5000);
            return line(socket);
        } catch (java.net.SocketException e) {
            return "";
        }
    }

    /** @param challenge null for the right one */
    private static String v2(String token, String challenge, String service, String player) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            String[] greeting = line(socket).split(" ");
            Fakes.expect("greeted", greeting[0] + " " + greeting[1], "VOTIFIER 2");
            JsonObject vote = new JsonObject();
            vote.addProperty("serviceName", service);
            vote.addProperty("username", player);
            vote.addProperty("address", "1.2.3.4");
            vote.addProperty("timestamp", 1700000000000L);
            vote.addProperty("challenge", challenge == null ? greeting[2] : challenge);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            JsonObject message = new JsonObject();
            message.addProperty("payload", vote.toString());
            message.addProperty("signature", Base64.getEncoder().encodeToString(
                    mac.doFinal(vote.toString().getBytes(StandardCharsets.UTF_8))));
            socket.getOutputStream().write(frame(message.toString().getBytes(StandardCharsets.UTF_8)));
            return line(socket);
        }
    }

    /** Sends these bytes and waits for the answer or the end of the connection. */
    private static String raw(byte[] bytes) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            line(socket);
            socket.getOutputStream().write(bytes);
            socket.shutdownOutput();
            return line(socket);
        } catch (java.net.SocketException e) {
            return "";
        }
    }

    private static byte[] frame(byte[] json) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeShort(0x733A);
        out.writeShort(json.length);
        out.write(json);
        return buffer.toByteArray();
    }

    private static byte[] v1(PublicKey key, String text) throws Exception {
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return cipher.doFinal(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String line(Socket socket) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int c = socket.getInputStream().read(); c >= 0 && c != '\n'; c = socket.getInputStream().read()) {
            line.append((char) c);
        }
        return line.toString().strip();
    }

    private static String status(String answer) {
        return answer.isEmpty() ? "" : JsonParser.parseString(answer).getAsJsonObject().get("status").getAsString();
    }

    private VoteReceiverCheck() {
    }
}
