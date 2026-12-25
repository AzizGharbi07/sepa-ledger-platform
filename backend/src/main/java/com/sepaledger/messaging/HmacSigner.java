package com.sepaledger.messaging;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Computes and verifies HMAC-SHA256 webhook signatures in constant time.
 */
public final class HmacSigner {

    private static final String ALGORITHM = "HmacSHA256";
    private static final String PREFIX = "sha256=";

    private HmacSigner() {
    }

    public static String sign(String secret, String timestamp, String payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            String message = timestamp + "." + payload;
            byte[] raw = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(raw);
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }

    public static boolean verify(String secret, String timestamp, String payload, String providedSignature) {
        if (providedSignature == null || !providedSignature.startsWith(PREFIX)) {
            return false;
        }
        String expected = sign(secret, timestamp, payload);
        return MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8),
            providedSignature.getBytes(StandardCharsets.UTF_8)
        );
    }
}
