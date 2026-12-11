package me.alex4386.typhon.remote;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * The random parts of a link and the MACs over what goes through the mailbox. The web app computes
 * the same (src/transport/link.ts): {@code base64url(HMAC-SHA256(secret, kind + "\n" + id + "\n" + body))}.
 */
public final class Secrets {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private Secrets() {}

    /** {@code bytes} random bytes in base64url without padding. */
    public static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return B64.encodeToString(b);
    }

    /** The MAC of one message: kind is "offer", "answer" or "hello". */
    public static String mac(String secret, String kind, String id, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getUrlDecoder().decode(secret), "HmacSHA256"));
            return B64.encodeToString(mac.doFinal((kind + "\n" + id + "\n" + body).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is not available", e);
        }
    }

    /** Compares a MAC in constant time. */
    public static boolean verify(String secret, String kind, String id, String body, String mac) {
        if (mac == null) return false;
        byte[] want = mac(secret, kind, id, body).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(want, mac.getBytes(StandardCharsets.US_ASCII));
    }
}
