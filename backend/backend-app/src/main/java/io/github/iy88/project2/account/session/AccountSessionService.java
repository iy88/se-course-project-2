package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountIdentity;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.account.support.AccountSecurityFailures;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.RateLimited;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AccountSessionService {
    private final AccountIdentityProvider accounts;
    private final SessionGuardStore guards;
    private final SessionRedis redis;
    private final SessionSettings settings;
    private final AccountRateLimitSettings rateLimits;
    private final TransactionTemplate transactions;

    public AccountSessionService(AccountIdentityProvider accounts, SessionGuardStore guards, SessionRedis redis,
            SessionSettings settings, AccountRateLimitSettings rateLimits, PlatformTransactionManager tx) {
        this.accounts = accounts;
        this.guards = guards;
        this.redis = redis;
        this.settings = settings;
        this.rateLimits = rateLimits;
        transactions = new TransactionTemplate(tx);
    }

    public EntryTokenCodec.Entry entry(String ip, String cookie) {
        requireEntryKey();
        try {
            rateLimited(redis.verificationLimit(List.of(timed(AccountRateLimitSettings.Bucket.ENTRY_IP, ip))));
        } catch (SessionAccess.Unavailable failure) {
            throw dependencyUnavailable();
        }
        var now = now();
        return settings.entry().resume(cookie, now).orElseGet(() -> settings.entry().issue(now));
    }

    public Login signIn(String email, String password, String ip, String entry, String csrf) {
        String nonce = verifiedEntry(entry, csrf).orElseThrow(AccountSessionService::csrfFailure);
        var identityProvider = accounts.requireAvailable();
        String normalized = identityProvider.normalizeEmail(email);
        rateLimited(redis.verificationLimit(List.of(
                timed(AccountRateLimitSettings.Bucket.LOGIN_IP, ip),
                timed(AccountRateLimitSettings.Bucket.LOGIN_EMAIL, normalized),
                timed(AccountRateLimitSettings.Bucket.LOGIN_ENTRY, nonce))));

        requireIndependentCommit();
        var session = new Credentials(EntryTokenCodec.randomToken(), EntryTokenCodec.randomToken());
        var issued = store(() -> transactions.execute(status -> {
            var identity = verifyCredentials(identityProvider, normalized, password);
            var now = now();
            var guard = new SessionGuardEntity(UUID.randomUUID(), identity.accountId(), session.digest(),
                    EntryTokenCodec.digest(session.csrf()), identity.credentialVersion(), now,
                    now.plus(settings.absolute()));
            guards.insert(guard);
            return new Issued(guard, identity);
        }));
        Instant idle = idleExpiry(issued.guard(), issued.guard().issuedAt);
        try {
            long ttl = ttlMillis(idle);
            if (ttl <= 0) {
                throw new SessionAccess.Unavailable(null);
            }
            redis.write(session.digest(), new SessionRedis.Activity(issued.guard().sessionId, issued.guard().issuedAt),
                    ttl);
        } catch (SessionAccess.Unavailable failure) {
            revoke(session.digest());
            throw failure;
        }
        return new Login(session, view(issued.identity(), issued.guard(), idle));
    }

    private AccountIdentity verifyCredentials(AccountSessionIdentity provider, String email, String password) {
        return switch (provider.verifyForSession(email, password)) {
            case AccountSessionIdentity.Verified success -> success.identity();
            case AccountSessionIdentity.Rejected rejection -> throw credentialFailure(rejection);
        };
    }

    public Optional<IdentityView> current(String token) {
        return authenticate(token, true).map(result -> view(result.identity(), result.guard(), result.idle()));
    }

    public Optional<SessionAccess.Identity> resolve(String token) {
        return authenticate(token, true).map(result ->
                new SessionAccess.Identity(result.identity().accountId(), result.identity().accessLevel()));
    }

    public boolean matchesSessionCsrf(String token, String csrf) {
        return EntryTokenCodec.validToken(csrf) && authenticate(token, false)
                .filter(s -> EntryTokenCodec.same(s.guard().csrfDigest, EntryTokenCodec.digest(csrf))).isPresent();
    }

    public boolean matchesEntryCsrf(String token, String csrf) {
        return verifiedEntry(token, csrf).isPresent();
    }

    public void signOut(String token) {
        if (!EntryTokenCodec.validToken(token)) {
            return;
        }
        String digest = EntryTokenCodec.digest(token);
        revoke(digest);
        try {
            redis.delete(digest);
        } catch (SessionAccess.Unavailable ignored) {
            // PostgreSQL already revoked the guard. The residual projection cannot authorize and will expire.
        }
    }

    private void revoke(String digest) {
        requireIndependentCommit();
        store(() -> {
            transactions.executeWithoutResult(status -> guards.revoke(digest, now()));
            return null;
        });
    }

    private static void requireIndependentCommit() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Session mutation must own its commit boundary");
        }
    }

    public String entryNonce(String token, String csrf) {
        return verifiedEntry(token, csrf).orElseThrow(AccountSessionService::csrfFailure);
    }

    public Actor securityActor(String token) {
        return authenticate(token, false).map(value ->
                new Actor(value.identity().accountId(), value.identity().email(), value.guard().credentialVersion))
                .orElseThrow(AccountSecurityFailures::authenticate);
    }

    public record Actor(UUID accountId, String email, long credentialVersion) { }

    private Optional<String> verifiedEntry(String token, String csrf) {
        requireEntryKey();
        return settings.entry().verifiedNonce(token, csrf, now());
    }

    private void requireEntryKey() {
        if (!settings.entry().configured()) {
            throw dependencyUnavailable();
        }
    }

    private Optional<Authenticated> authenticate(String token, boolean renew) {
        if (!EntryTokenCodec.validToken(token)) {
            return Optional.empty();
        }
        String digest = EntryTokenCodec.digest(token);
        var activity = redis.read(digest);
        if (activity.isEmpty()) {
            return Optional.empty();
        }
        var result = store(() -> loadAuthenticated(digest, activity.get()));
        return renew ? result.flatMap(value -> renew(digest, activity.get(), value)) : result;
    }

    private Optional<Authenticated> loadAuthenticated(String digest, SessionRedis.Activity activity) {
        var stored = guards.findActive(digest);
        if (stored.isEmpty() || !stored.get().sessionId.equals(activity.sessionId())) {
            return Optional.empty();
        }
        var guard = stored.get();
        var idle = idleExpiry(guard, activity.lastActivity());
        if (!idle.isAfter(now())) {
            return Optional.empty();
        }
        return accounts.requireAvailable().findIdentity(guard.accountId).filter(identity ->
                identity.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                && identity.credentialVersion() == guard.credentialVersion)
                .map(identity -> new Authenticated(identity, guard, idle));
    }

    private Optional<Authenticated> renew(String digest, SessionRedis.Activity previous, Authenticated result) {
        Instant now = now();
        if (!result.idle().isAfter(now)) {
            return Optional.empty();
        }
        if (!now.isAfter(previous.lastActivity().plus(settings.renew()))) {
            return Optional.of(result);
        }
        Instant idle = idleExpiry(result.guard(), now);
        long ttl = ttlMillis(idle);
        if (ttl <= 0) {
            return Optional.empty();
        }
        if (redis.renew(digest, previous, new SessionRedis.Activity(previous.sessionId(), now), ttl)) {
            return Optional.of(new Authenticated(result.identity(), result.guard(), idle));
        }
        // Another request may have renewed the same session; never recreate a deleted projection.
        return redis.read(digest).flatMap(activity -> store(() -> loadAuthenticated(digest, activity)));
    }

    private Instant idleExpiry(SessionGuardEntity guard, Instant lastActivity) {
        Instant idle = lastActivity.plus(settings.idle());
        return idle.isBefore(guard.absoluteExpiresAt) ? idle : guard.absoluteExpiresAt;
    }

    private long ttlMillis(Instant expiresAt) {
        return Duration.between(now(), expiresAt).toMillis();
    }

    private Instant now() {
        return settings.clock().instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private static <T> T store(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException | TransactionException | AccountSessionIdentity.Unavailable failure) {
            throw dependencyUnavailable();
        }
    }

    private SessionRedis.TimedQuota timed(AccountRateLimitSettings.Bucket bucket, String key) {
        var rule = rateLimits.rule(bucket);
        return new SessionRedis.TimedQuota(bucket.name().toLowerCase(java.util.Locale.ROOT) + ":"
                + EntryTokenCodec.digest(key), rule.maximum(), rule.window().toMillis());
    }

    private static void rateLimited(long seconds) {
        if (seconds > 0) {
            throw new RateLimited(seconds);
        }
    }

    private static ApiFailure credentialFailure(AccountSessionIdentity.Rejected rejection) {
        if (rejection == AccountSessionIdentity.Rejected.DISABLED) {
            return new ApiFailure(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "This account is disabled.");
        }
        return new ApiFailure(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email or password is incorrect.");
    }

    private static ApiFailure csrfFailure() {
        return new ApiFailure(HttpStatus.FORBIDDEN, "CSRF_INVALID", "Request could not be verified.");
    }

    private static ApiFailure dependencyUnavailable() {
        return new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "Account service is temporarily unavailable.");
    }

    private static IdentityView view(AccountIdentity identity, SessionGuardEntity guard, Instant idle) {
        return new IdentityView(identity.accountId(), identity.displayName(), identity.email(), identity.accessLevel(),
                identity.role(), identity.teacherQualificationStatus(), identity.accountStatus(), identity.revision(),
                new Expiry(guard.issuedAt, guard.absoluteExpiresAt, idle));
    }

    private record Issued(SessionGuardEntity guard, AccountIdentity identity) { }

    private record Authenticated(AccountIdentity identity, SessionGuardEntity guard, Instant idle) { }

    record Credentials(String token, String csrf) {
        String digest() {
            return EntryTokenCodec.digest(token);
        }

        @Override
        public String toString() {
            return "Credentials[redacted]";
        }
    }

    record Login(Credentials credentials, IdentityView identity) { }

    record IdentityView(UUID accountId, String displayName, String email,
            AccessLevel accessLevel,
            AccountSessionIdentity.Role role, AccountSessionIdentity.TeacherQualificationStatus teacherQualificationStatus,
            AccountSessionIdentity.AccountStatus accountStatus, long revision, Expiry session) { }

    record Expiry(Instant issuedAt, Instant absoluteExpiresAt, Instant idleExpiresAt) { }
}
