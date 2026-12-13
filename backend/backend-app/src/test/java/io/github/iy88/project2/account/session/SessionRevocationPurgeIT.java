package io.github.iy88.project2.account.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import io.github.iy88.project2.account.testsupport.SessionTestFixture;

import java.sql.Timestamp;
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
    private static final int HISTORY_COUNT = 70_000;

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

    @Test
    void largeHistoryReturnsOnlyUnexpiredKeysFromTheCurrentRevocation() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var transactions = new TransactionTemplate(fixture.transactions());
            Instant now = fixture.clock.instant();
            UUID otherAccount = UUID.randomUUID();
            fixture.jdbc().update("""
                    INSERT INTO public.account
                    (id, email_normalized, display_name, password_hash, email_verified_at, role,
                     teacher_qualification_status, account_status)
                    VALUES (?, 'other@example.test', 'Other student', 'not-used', now(),
                            'STUDENT', 'NONE', 'ENABLED')
                    """, otherAccount);
            // generate_series builds more history than the JDBC parameter limit in one statement.
            fixture.jdbc().update("""
                    INSERT INTO public.session_guard
                    (session_id, account_id, token_digest, csrf_digest, credential_version, issued_at,
                     absolute_expires_at)
                    SELECT gen_random_uuid(), ?, 'history-' || md5(n::text), 'csrf-history-' || md5(n::text),
                           1, ?, ?
                    FROM generate_series(1, ?::int) AS g(n)
                    """, fixture.id, Timestamp.from(now.minus(Duration.ofDays(2))),
                    Timestamp.from(now.minus(Duration.ofDays(1))), HISTORY_COUNT);
            var justAfterBoundary = storedSession(fixture, fixture.id, now, now.plusMillis(1));
            var active = storedSession(fixture, fixture.id, now.minus(Duration.ofHours(1)),
                    now.plus(Duration.ofDays(1)));
            var atBoundary = storedSession(fixture, fixture.id, now.minus(Duration.ofHours(1)), now);
            var expired = storedSession(fixture, fixture.id, now.minus(Duration.ofHours(2)),
                    now.minusSeconds(1));
            var otherActive = storedSession(fixture, otherAccount, now, now.plus(Duration.ofDays(1)));
            var cache = mock(SessionRedis.class);
            var revocation = new AccountSessionRevocation(fixture.guards(), cache, fixture.settings());

            transactions.executeWithoutResult(status -> revocation.revokeAll(fixture.id));

            // Only newly revoked sessions that are still before their absolute expiry produce cache keys.
            verify(cache).delete(justAfterBoundary.digest());
            verify(cache).delete(active.digest());
            verifyNoMoreInteractions(cache);
            assertThat(fixture.count("session_revocation")).isEqualTo(HISTORY_COUNT + 4);
            assertThat(fixture.count("session_guard")).isEqualTo(HISTORY_COUNT + 5);
            transactions.executeWithoutResult(status -> {
                assertThat(fixture.guards().findActive(active.digest())).isEmpty();
                assertThat(fixture.guards().findActive(atBoundary.digest())).isEmpty();
                assertThat(fixture.guards().findActive(expired.digest())).isEmpty();
                assertThat(fixture.guards().findActive(otherActive.digest())).isPresent();
            });

            transactions.executeWithoutResult(status -> revocation.revokeAll(fixture.id));

            // A repeated claim inserts nothing, so it must not purge cache keys again.
            verifyNoMoreInteractions(cache);
            assertThat(fixture.count("session_revocation")).isEqualTo(HISTORY_COUNT + 4);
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

    private static Session storedSession(SessionTestFixture fixture, UUID accountId, Instant issuedAt,
            Instant absoluteExpiry) {
        UUID id = UUID.randomUUID();
        String digest = "purge-" + UUID.randomUUID();
        new TransactionTemplate(fixture.transactions()).executeWithoutResult(status ->
                fixture.guards().insert(new SessionGuardEntity(id, accountId, digest, "csrf-" + id, 1, issuedAt,
                        absoluteExpiry)));
        return new Session(id, digest);
    }
}
