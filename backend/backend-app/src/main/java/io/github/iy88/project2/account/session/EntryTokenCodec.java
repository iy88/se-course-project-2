package io.github.iy88.project2.account.session;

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

public final class EntryTokenCodec {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final byte[] key;

    public EntryTokenCodec(String base64Key) {
        if (base64Key.isBlank()) {
            key = null;
        } else {
            key = Base64.getUrlDecoder().decode(base64Key);
            if (key.length < 32) {
                throw new IllegalArgumentException("SESSION_ENTRY_SIGNING_KEY must contain at least 32 bytes");
            }
        }
    }

    public boolean configured() {
        return key != null;
    }

    public Entry issue(Instant now) {
        var expiresAt = Instant.ofEpochSecond(now.getEpochSecond() + 1800);
        String nonce = randomToken();
        String payload = "v1." + expiresAt.getEpochSecond() + "." + nonce;
        return new Entry(payload + "." + sign("entry." + payload), sign("csrf." + payload), expiresAt);
    }

    public Optional<String> verifiedNonce(String token, String csrf, Instant now) {
        if (!validToken(csrf)) {
            return Optional.empty();
        }
        return resume(token, now).filter(entry -> same(csrf, entry.csrf()))
                .map(entry -> token.split("\\.", -1)[2]);
    }

    public Optional<Entry> resume(String token, Instant now) {
        if (token == null || token.length() > 115) {
            return Optional.empty();
        }
        var parts = token.split("\\.", -1);
        if (parts.length != 4 || !"v1".equals(parts[0]) || !validToken(parts[2]) || !validToken(parts[3])) {
            return Optional.empty();
        }
        String payload = String.join(".", parts[0], parts[1], parts[2]);
        if (!same(parts[3], sign("entry." + payload))) {
            return Optional.empty();
        }
        try {
            var expiresAt = Instant.ofEpochSecond(Long.parseLong(parts[1]));
            return expiresAt.isAfter(now) ? Optional.of(new Entry(token, sign("csrf." + payload), expiresAt))
                    : Optional.empty();
        } catch (NumberFormatException | java.time.DateTimeException ignored) {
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

    public static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    public static boolean validToken(String value) {
        return value != null && TOKEN.matcher(value).matches();
    }

    public static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Cannot calculate SHA-256", failure);
        }
    }

    public static boolean same(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.US_ASCII), right.getBytes(StandardCharsets.US_ASCII));
    }

    public record Entry(String cookie, String csrf, Instant expiresAt) { }
}
