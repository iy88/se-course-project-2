package io.github.iy88.project2.account.session;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.account.testsupport.SessionTestFixture;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class SessionRevocationPurgeIT {
    private static final Duration CACHE_LIFE = Duration.ofHours(1);

    @Test
    void revokingEverySessionPurgesOnlySessionsRevokedByThatCall() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var transactions = new TransactionTemplate(fixture.transactions());
            Instant now = fixture.clock.instant();
            var revokedEarlier = session(fixture, now.minus(Duration.ofDays(2)), now.plus(Duration.ofDays(1)), true);
            var expired = session(fixture, now.minus(Duration.ofDays(2)), now.minusSeconds(1), false);
            var active = session(fixture, now.minus(Duration.ofHours(1)), now.plus(Duration.ofDays(1)), false);
            var otherActive = session(fixture, now, now.plus(Duration.ofDays(1)), false);
            var revocation = new AccountSessionRevocation(fixture.guards(), fixture.redis, fixture.settings());

            transactions.executeWithoutResult(status -> revocation.revokeAll(fixture.id));

            assertThat(fixture.redis.read(active.digest())).isEmpty();
            assertThat(fixture.redis.read(otherActive.digest())).isEmpty();
            assertThat(fixture.redis.read(revokedEarlier.digest())).isPresent();
            assertThat(fixture.redis.read(expired.digest())).isPresent();
            assertThat(fixture.count("session_revocation")).isEqualTo(4);
            Optional<SessionGuardEntity> stored = transactions.execute(status ->
                    fixture.guards().findActive(active.digest()));
            assertThat(stored).isEmpty();
        }
    }

    private record Session(UUID id, String digest) { }

    private static Session session(SessionTestFixture fixture, Instant issuedAt, Instant absoluteExpiry,
            boolean revoked) {
        UUID id = UUID.randomUUID();
        String digest = "purge-" + UUID.randomUUID();
        new TransactionTemplate(fixture.transactions()).executeWithoutResult(status ->
                fixture.guards().insert(new SessionGuardEntity(id, fixture.id, digest, "csrf-" + id, 1, issuedAt,
                        absoluteExpiry)));
        if (revoked) {
            fixture.jdbc().update("INSERT INTO public.session_revocation (session_id,revoked_at) VALUES (?, now())",
                    id);
        }
        fixture.redis.write(digest, new SessionRedis.Activity(id, issuedAt), CACHE_LIFE.toMillis());
        return new Session(id, digest);
    }
}
