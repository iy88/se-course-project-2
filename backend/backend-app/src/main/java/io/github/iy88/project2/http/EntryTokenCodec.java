package io.github.iy88.project2.http;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class EntryTokenCodec {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final byte[] key;

    EntryTokenCodec(String base64Key) {
        if (base64Key.isBlank()) {
            key = null;
        } else {
            key = Base64.getUrlDecoder().decode(base64Key);
            if (key.length < 32) {
                throw new IllegalArgumentException("SESSION_ENTRY_SIGNING_KEY must contain at least 32 bytes");
            }
        }
    }

    boolean configured() {
        return key != null;
    }

    Entry issue(Instant now) {
        var expiresAt = Instant.ofEpochSecond(now.getEpochSecond() + 1800);
        String nonce = randomToken();
        String payload = "v1." + expiresAt.getEpochSecond() + "." + nonce;
        return new Entry(payload + "." + sign("entry." + payload), sign("csrf." + payload), expiresAt);
    }

    Optional<String> verifiedNonce(String token, String csrf, Instant now) {
        if (token == null || token.length() > 115 || !validToken(csrf)) {
            return Optional.empty();
        }
        var parts = token.split("\\.", -1);
        if (parts.length != 4 || !"v1".equals(parts[0]) || !validToken(parts[2]) || !validToken(parts[3])) {
            return Optional.empty();
        }
        String payload = String.join(".", parts[0], parts[1], parts[2]);
        if (!same(parts[3], sign("entry." + payload)) || !same(csrf, sign("csrf." + payload))) {
            return Optional.empty();
        }
        try {
            return Long.parseLong(parts[1]) > now.getEpochSecond() ? Optional.of(parts[2]) : Optional.empty();
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    private String sign(String text) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return BASE64.encodeToString(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Cannot sign entry", failure);
        }
    }

    static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    static boolean validToken(String value) {
        return value != null && TOKEN.matcher(value).matches();
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Cannot calculate SHA-256", failure);
        }
    }

    static boolean same(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.US_ASCII), right.getBytes(StandardCharsets.US_ASCII));
    }

    record Entry(String cookie, String csrf, Instant expiresAt) { }
}
