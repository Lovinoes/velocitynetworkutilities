package de.lovinoes.velocitynetworkvotes;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * What proves that a vote comes from a vote site: an RSA key for the old protocol, whose public
 * half the site is given, and a shared token for the new one.
 *
 * The key files are the ones NuVotifier writes, so an existing pair can simply be copied over.
 */
public record VoteKeys(PrivateKey privateKey, String token) {

    public static VoteKeys load(Path directory) throws IOException, GeneralSecurityException {
        Files.createDirectories(directory);
        Path privateFile = directory.resolve("private.key");
        if (!Files.exists(privateFile)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            Files.writeString(directory.resolve("public.key"), Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
            Files.writeString(privateFile, Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()));
        }
        Path tokenFile = directory.resolve("token.txt");
        if (!Files.exists(tokenFile)) {
            Files.writeString(tokenFile, randomText());
        }

        byte[] encoded = Base64.getMimeDecoder().decode(Files.readString(privateFile, StandardCharsets.US_ASCII));
        PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(encoded));
        String token = Files.readString(tokenFile).strip();
        if (token.isEmpty()) {
            // With it anyone could sign a vote with nothing.
            throw new IOException(tokenFile + " is empty. Delete it to get a new token.");
        }
        return new VoteKeys(privateKey, token);
    }

    /** 130 random bits as letters and digits. */
    static String randomText() {
        return new BigInteger(130, new SecureRandom()).toString(32);
    }
}
