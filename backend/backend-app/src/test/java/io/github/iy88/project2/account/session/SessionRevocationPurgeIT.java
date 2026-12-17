package io.github.iy88.project2.account.session;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.account.testsupport.SessionTestFixture;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class SessionRevocationPurgeIT {
    private static final Duration CACHE_LIFE = Duration.ofHours(1);
    private static final int HISTORY_COUNT = 70_000;

    @Test
    void revocationPurgesOnlyCurrentUnexpiredKeysEvenWithLargeHistory() throws Exception {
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
            var revokedLookup = transactions.execute(status -> fixture.guards().findActive(active.digest()));
            assertThat(revokedLookup).isEmpty();

            fixture.jdbc().update("DELETE FROM public.session_guard");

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
            var justAfterBoundary = cachedSession(fixture, fixture.id, now, now.plusMillis(1));
            var current = cachedSession(fixture, fixture.id, now.minus(Duration.ofHours(1)),
                    now.plus(Duration.ofDays(1)));
            var atBoundary = cachedSession(fixture, fixture.id, now.minus(Duration.ofHours(1)), now);
            var stale = cachedSession(fixture, fixture.id, now.minus(Duration.ofHours(2)), now.minusSeconds(1));
            var otherCached = cachedSession(fixture, otherAccount, now, now.plus(Duration.ofDays(1)));

            transactions.executeWithoutResult(status -> revocation.revokeAll(fixture.id));

            assertThat(fixture.redis.read(justAfterBoundary.digest())).isEmpty();
            assertThat(fixture.redis.read(current.digest())).isEmpty();
            assertThat(fixture.redis.read(atBoundary.digest())).isPresent();
            assertThat(fixture.redis.read(stale.digest())).isPresent();
            assertThat(fixture.redis.read(otherCached.digest())).isPresent();
            assertThat(fixture.count("session_revocation")).isEqualTo(HISTORY_COUNT + 4);
            assertThat(fixture.count("session_guard")).isEqualTo(HISTORY_COUNT + 5);
            transactions.executeWithoutResult(status -> {
                assertThat(fixture.guards().findActive(current.digest())).isEmpty();
                assertThat(fixture.guards().findActive(atBoundary.digest())).isEmpty();
                assertThat(fixture.guards().findActive(stale.digest())).isEmpty();
                assertThat(fixture.guards().findActive(otherCached.digest())).isPresent();
            });

            transactions.executeWithoutResult(status -> revocation.revokeAll(fixture.id));

            assertThat(fixture.count("session_revocation")).isEqualTo(HISTORY_COUNT + 4);
            assertThat(fixture.redis.read(otherCached.digest())).isPresent();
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

    private static Session cachedSession(SessionTestFixture fixture, UUID accountId, Instant issuedAt,
            Instant absoluteExpiry) {
        Session session = storedSession(fixture, accountId, issuedAt, absoluteExpiry);
        fixture.redis.write(session.digest(), new SessionRedis.Activity(session.id(), issuedAt),
                CACHE_LIFE.toMillis());
        return session;
    }
}
