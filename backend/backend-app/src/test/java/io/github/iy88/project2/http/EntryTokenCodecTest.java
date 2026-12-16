package io.github.iy88.project2.http;

import io.github.iy88.project2.account.session.EntryTokenCodec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class EntryTokenCodecTest {
    @Test
    void issuesAContextThatOnlyAcceptsItsOwnCsrfUntilExpiry() {
        String key = Base64.getUrlEncoder().encodeToString(new byte[32]);
        var codec = new EntryTokenCodec(key);
        var now = Instant.parse("2026-12-07T10:00:00Z");
        var entry = codec.issue(now);
        var other = codec.issue(now);
        assertThat(codec.verifiedNonce(entry.cookie(), entry.csrf(), now)).isPresent();
        assertThat(codec.verifiedNonce(entry.cookie(), other.csrf(), now)).isEmpty();
        assertThat(codec.verifiedNonce(entry.cookie(), entry.csrf(), entry.expiresAt())).isEmpty();
        assertThatThrownBy(() -> new EntryTokenCodec("")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SESSION_ENTRY_SIGNING_KEY");
        assertThatThrownBy(() -> new EntryTokenCodec("YWJj")).isInstanceOf(IllegalArgumentException.class);
    }
}
