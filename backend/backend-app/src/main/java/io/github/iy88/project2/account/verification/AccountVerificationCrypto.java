package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.support.AccountSecurityFailures;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class AccountVerificationCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int NONCE_BYTES = 12;
    private final byte[] key;

    public AccountVerificationCrypto(@Value("${ACCOUNT_VERIFICATION_KEY:}") String base64Key) {
        key = base64Key.isBlank() ? null : Base64.getUrlDecoder().decode(base64Key);
        if (key != null && key.length != 32) {
            throw new IllegalArgumentException("ACCOUNT_VERIFICATION_KEY must contain 32 random bytes");
        }
    }

    public boolean configured() {
        return key != null;
    }

    public String digest(String domain, String... parts) {
        requireConfigured();
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(domain.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            for (String value : parts) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                mac.update(bytes);
            }
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Verification cryptography unavailable", failure);
        }
    }

    public String issueCode() {
        return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    }

    public String issueInvitationToken() {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    public static boolean isInvitationToken(String token) {
        return token != null && token.length() == 43 && token.matches("[A-Za-z0-9_-]+");
    }

    public String invitationDigest(String token) {
        return digest("account-invitation-token-v1", token);
    }

    public String protect(UUID id, String code) {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        byte[] encrypted = process(Cipher.ENCRYPT_MODE, id, nonce, code.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().encodeToString(ByteBuffer.allocate(nonce.length + encrypted.length)
                .put(nonce).put(encrypted).array());
    }

    public String unprotect(UUID id, String value) {
        byte[] ciphertext = Base64.getUrlDecoder().decode(value);
        if (ciphertext.length != NONCE_BYTES + 6 + 16 && ciphertext.length != NONCE_BYTES + 43 + 16) {
            throw new IllegalArgumentException("Invalid verification payload");
        }
        byte[] nonce = java.util.Arrays.copyOfRange(ciphertext, 0, NONCE_BYTES);
        byte[] encrypted = java.util.Arrays.copyOfRange(ciphertext, NONCE_BYTES, ciphertext.length);
        return new String(process(Cipher.DECRYPT_MODE, id, nonce, encrypted), StandardCharsets.US_ASCII);
    }

    private byte[] process(int mode, UUID id, byte[] nonce, byte[] value) {
        try {
            byte[] transport = HexFormat.of().parseHex(digest("smtp-payload-v1"));
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(transport, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(id.toString().getBytes(StandardCharsets.US_ASCII));
            return cipher.doFinal(value);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Verification payload unavailable", failure);
        }
    }

    private void requireConfigured() {
        if (key == null) {
            throw AccountSecurityFailures.unavailable();
        }
    }
}
