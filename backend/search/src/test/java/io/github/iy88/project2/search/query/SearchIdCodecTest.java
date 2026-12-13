package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SearchIdCodecTest {
    private static final String SIGNING_KEY = "0123456789abcdef0123456789abcdef";
    private static final String OTHER_SIGNING_KEY = "fedcba9876543210fedcba9876543210";
    private static final String FINGERPRINT = "c0ffee".repeat(10) + "abcd";

    @Test
    void acceptsIdsAcrossInstancesSharingTheKey() {
        SearchIdCodec first = new SearchIdCodec(SIGNING_KEY);
        SearchIdCodec second = new SearchIdCodec(SIGNING_KEY);

        UUID id = first.issue(FINGERPRINT);

        assertThat(first.accepts(FINGERPRINT, id)).isTrue();
        assertThat(second.accepts(FINGERPRINT, id)).isTrue();
        assertThat(first.issue(FINGERPRINT)).isNotEqualTo(id);
    }

    @Test
    void keepsTheVersion4AndRfc4122Variant() {
        UUID id = new SearchIdCodec(SIGNING_KEY).issue(FINGERPRINT);

        assertThat(id.version()).isEqualTo(4);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void rejectsIdsIssuedUnderAnotherKey() {
        UUID id = new SearchIdCodec(SIGNING_KEY).issue(FINGERPRINT);

        assertThat(new SearchIdCodec(OTHER_SIGNING_KEY).accepts(FINGERPRINT, id)).isFalse();
    }

    @Test
    void rejectsTamperedIds() {
        SearchIdCodec codec = new SearchIdCodec(SIGNING_KEY);
        UUID id = codec.issue(FINGERPRINT);

        UUID tamperedHigh = new UUID(id.getMostSignificantBits() ^ 1L, id.getLeastSignificantBits());
        UUID tamperedLow = new UUID(id.getMostSignificantBits(), id.getLeastSignificantBits() ^ 1L);

        assertThat(codec.accepts(FINGERPRINT, tamperedHigh)).isFalse();
        assertThat(codec.accepts(FINGERPRINT, tamperedLow)).isFalse();
    }

    @Test
    void rejectsIdsIssuedForAnotherFingerprint() {
        SearchIdCodec codec = new SearchIdCodec(SIGNING_KEY);
        UUID id = codec.issue(FINGERPRINT);

        assertThat(codec.accepts(FINGERPRINT + "0", id)).isFalse();
        assertThat(codec.accepts("", id)).isFalse();
    }

    @Test
    void derivesTheSameStorageScopeAcrossInstancesSharingTheKey() {
        SearchIdCodec first = new SearchIdCodec(SIGNING_KEY);
        SearchIdCodec second = new SearchIdCodec(SIGNING_KEY);

        assertThat(first.storageScope(FINGERPRINT))
                .isEqualTo(second.storageScope(FINGERPRINT))
                .matches("[0-9a-f]{64}");
    }

    @Test
    void separatesStorageScopesAcrossSigningKeys() {
        assertThat(new SearchIdCodec(SIGNING_KEY).storageScope(FINGERPRINT))
                .isNotEqualTo(new SearchIdCodec(OTHER_SIGNING_KEY).storageScope(FINGERPRINT));
    }

    @Test
    void keepsIdsSignedForTheStorageScopeValid() {
        SearchIdCodec first = new SearchIdCodec(SIGNING_KEY);
        SearchIdCodec second = new SearchIdCodec(SIGNING_KEY);
        String scope = first.storageScope(FINGERPRINT);
        UUID id = first.issue(scope);

        assertThat(second.accepts(scope, id)).isTrue();
        assertThat(second.accepts(FINGERPRINT, id)).isFalse();
    }

    @Test
    void rejectsIdsWithAnInvalidVersionVariantOrMissingInput() {
        SearchIdCodec codec = new SearchIdCodec(SIGNING_KEY);
        UUID id = codec.issue(FINGERPRINT);
        UUID wrongVersion = new UUID(
                (id.getMostSignificantBits() & 0xFFFF_FFFF_FFFF_0FFFL) | 0x0000_0000_0000_1000L,
                id.getLeastSignificantBits());
        UUID wrongVariant = new UUID(
                id.getMostSignificantBits(),
                (id.getLeastSignificantBits() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x4000_0000_0000_0000L);

        assertThat(codec.accepts(FINGERPRINT, wrongVersion)).isFalse();
        assertThat(codec.accepts(FINGERPRINT, wrongVariant)).isFalse();
        assertThat(codec.accepts(FINGERPRINT, null)).isFalse();
        assertThat(codec.accepts(null, id)).isFalse();
    }

    @Test
    void requiresAtLeast32Utf8BytesOfSigningKey() {
        assertThatThrownBy(() -> new SearchIdCodec(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new SearchIdCodec("a".repeat(31)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SearchIdCodec("密".repeat(10)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(new SearchIdCodec("a".repeat(32))).isNotNull();
        assertThat(new SearchIdCodec("密".repeat(11))).isNotNull();
    }

    @Test
    void rejectsIssuingForANullFingerprint() {
        SearchIdCodec codec = new SearchIdCodec(SIGNING_KEY);

        assertThatThrownBy(() -> codec.issue(null)).isInstanceOf(NullPointerException.class);
    }
}
