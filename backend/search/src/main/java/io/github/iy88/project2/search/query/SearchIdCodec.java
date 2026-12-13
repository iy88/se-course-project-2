package io.github.iy88.project2.search.query;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs and verifies scope-bound search ids without a cache lookup. The high 64 bits come from a
 * secure random version-4 UUID, while the low 64 bits carry an HMAC-SHA256 tag over that prefix and
 * the scope fingerprint. Verification therefore needs only the shared signing key, so evicting a
 * Redis entry cannot invalidate ids that were already issued for the same scope.
 */
public final class SearchIdCodec {
    private static final String DOMAIN = "project2/course-search-id/v1";
    private static final String STORAGE_DOMAIN = "storage/v1/";
    private static final String HMAC_SHA_256 = "HmacSHA256";
    private static final int MIN_SIGNING_KEY_BYTES = 32;
    private static final int VERSION_4 = 4;
    private static final int VARIANT_RFC_4122 = 2;
    private static final long VARIANT_CLEAR = 0x3FFF_FFFF_FFFF_FFFFL;
    private static final long VARIANT_SET = 0x8000_0000_0000_0000L;

    private final byte[] subkey;

    /**
     * Creates a codec from a shared signing key. The key must provide at least 32 UTF-8 bytes; a
     * domain-separated subkey is derived with HmacSHA256 so this codec cannot reuse the raw key.
     */
    public SearchIdCodec(String signingKey) {
        Objects.requireNonNull(signingKey, "signingKey");
        byte[] key = signingKey.getBytes(StandardCharsets.UTF_8);
        if (key.length < MIN_SIGNING_KEY_BYTES) {
            throw new IllegalArgumentException("signingKey must contain at least 32 UTF-8 bytes");
        }
        subkey = hmac(key, DOMAIN.getBytes(StandardCharsets.UTF_8));
        Arrays.fill(key, (byte) 0);
    }

    /** Issues a random version-4 id whose low 64 bits are signed for the given scope fingerprint. */
    public UUID issue(String fingerprint) {
        Objects.requireNonNull(fingerprint, "fingerprint");
        long high = UUID.randomUUID().getMostSignificantBits();
        long low = (signature(high, fingerprint) & VARIANT_CLEAR) | VARIANT_SET;
        return new UUID(high, low);
    }

    /**
     * Returns whether the id keeps the version-4/RFC 4122 shape and its signature matches the
     * fingerprint. Malformed values are rejected without further work.
     */
    public boolean accepts(String fingerprint, UUID id) {
        if (fingerprint == null || id == null) {
            return false;
        }
        long high = id.getMostSignificantBits();
        long low = id.getLeastSignificantBits();
        if (((high >>> 12) & 0xFL) != VERSION_4 || (low >>> 62) != VARIANT_RFC_4122) {
            return false;
        }
        long expected = (signature(high, fingerprint) & VARIANT_CLEAR) | VARIANT_SET;
        return MessageDigest.isEqual(encoded(expected), encoded(low));
    }

    /**
     * Returns the snapshot namespace for a scope fingerprint. The signing key is part of the input, so
     * a rotated key yields a new namespace and the first search after rotation cannot read snapshots
     * whose ids were signed by the previous key.
     */
    String storageScope(String fingerprint) {
        Objects.requireNonNull(fingerprint, "fingerprint");
        byte[] value = (STORAGE_DOMAIN + fingerprint).getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(hmac(subkey, value));
    }

    private static byte[] hmac(byte[] key, byte[] value) {
        try {
            var mac = Mac.getInstance(HMAC_SHA_256);
            mac.init(new SecretKeySpec(key, HMAC_SHA_256));
            return mac.doFinal(value);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HmacSHA256 is required", failure);
        }
    }

    private long signature(long high, String fingerprint) {
        byte[] scope = fingerprint.getBytes(StandardCharsets.UTF_8);
        try {
            var mac = Mac.getInstance(HMAC_SHA_256);
            mac.init(new SecretKeySpec(subkey, HMAC_SHA_256));
            mac.update(encoded(high));
            mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(scope.length).array());
            return ByteBuffer.wrap(mac.doFinal(scope)).getLong();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HmacSHA256 is required", failure);
        }
    }

    private static byte[] encoded(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }
}
