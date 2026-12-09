package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.kernel.AccountEmail;
import io.github.iy88.project2.account.security.AccountSecurityAccounts.CredentialState;
import io.github.iy88.project2.account.security.AccountSecurityAccounts;
import io.github.iy88.project2.account.session.AccountSessionRevoker;
import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.account.session.AccountRateLimitSettings;
import io.github.iy88.project2.account.session.AccountRateLimitSettings.Bucket;
import io.github.iy88.project2.account.session.EntryTokenCodec;
import io.github.iy88.project2.account.session.SessionRedis;
import io.github.iy88.project2.account.session.SessionSettings;
import io.github.iy88.project2.account.support.AccountSecurityFailures;
import io.github.iy88.project2.account.verification.AccountEmailCodes;
import io.github.iy88.project2.account.verification.AccountVerificationCrypto;
import io.github.iy88.project2.account.verification.AccountVerificationOutbox;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;
import io.github.iy88.project2.account.verification.AccountVerificationStore;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.RateLimited;
import static io.github.iy88.project2.account.support.AccountSecurityFailures.BAD_CODE;
import static io.github.iy88.project2.account.support.AccountSecurityFailures.IN_USE;
import static io.github.iy88.project2.account.support.AccountSecurityFailures.UNCHANGED;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AccountLifecycleSecurity implements AccountEmailCodes {
    private final ObjectProvider<AccountSecurityAccounts> accounts;
    private final AccountVerificationStore codes;
    private final AccountVerificationCrypto crypto;
    private final AccountVerificationOutbox outbox;
    private final SessionRedis redis;
    private final SessionSettings settings;
    private final AccountVerificationSettings verificationSettings;
    private final AccountRateLimitSettings rateLimits;
    private final AccountSessionService sessions;
    private final AccountSessionRevoker revoker;
    private final TransactionTemplate tx;
    private final TransactionTemplate independent;

    AccountLifecycleSecurity(ObjectProvider<AccountSecurityAccounts> accounts, AccountVerificationStore codes,
            AccountVerificationCrypto crypto, AccountVerificationOutbox outbox, SessionRedis redis,
            SessionSettings settings, AccountVerificationSettings verificationSettings,
            AccountRateLimitSettings rateLimits,
            AccountSessionService sessions, AccountSessionRevoker revoker, PlatformTransactionManager manager) {
        this.accounts = accounts;
        this.codes = codes;
        this.crypto = crypto;
        this.outbox = outbox;
        this.redis = redis;
        this.settings = settings;
        this.verificationSettings = verificationSettings;
        this.rateLimits = rateLimits;
        this.sessions = sessions;
        this.revoker = revoker;
        tx = new TransactionTemplate(manager);
        independent = new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public String entryNonce(String token, String csrf) {
        return sessions.entryNonce(token, csrf);
    }

    @Override
    public void checkEntryMutationLimit(String nonce, String ip, String email) {
        limit("ACCOUNT_ENTRY_RATE_LIMITED", List.of(
                quota(Bucket.ENTRY_IP, ip),
                quota(Bucket.ENTRY_NONCE, nonce),
                quota(Bucket.ENTRY_EMAIL, email)));
    }

    @Override
    public void checkInvitationEntryLimit(String nonce, String ip) {
        limit("ACCOUNT_ENTRY_RATE_LIMITED", List.of(
                quota(Bucket.INVITATION_IP, ip), quota(Bucket.INVITATION_NONCE, nonce)));
    }

    @Override
    public void checkInvitationEmailLimit(String email) {
        limit("ACCOUNT_ENTRY_RATE_LIMITED", List.of(quota(Bucket.INVITATION_EMAIL, email)));
    }

    @Override
    public Optional<InvitationCredential> findInvitation(String token) {
        return invitationCode(token).map(AccountLifecycleSecurity::invitationCredential);
    }

    @Override
    public Optional<InvitationState> invitationState(String token) {
        Instant now = now();
        var retained = retainedInvitation(token).orElse(null);
        if (retained == null) {
            return Optional.empty();
        }
        var state = new InvitationState(retained.email(), retained.purpose(), retained.invitationId(),
                retained.expiresAt(), !retained.expiresAt().isAfter(now));
        if (!state.expired()) {
            return Optional.of(state);
        }
        var provider = accounts.getIfAvailable();
        return provider != null && provider.findRenewableInvitation(retained.email(), retained.purpose(),
                        retained.invitationId(), now, now.minus(verificationSettings.expiredVerificationRetention()))
                .isPresent() ? Optional.of(state) : Optional.empty();
    }

    @Override
    public long resendExpiredInvitation(String token, String email, String entryNonce, String clientIp) {
        var retained = retainedInvitation(token).orElse(null);
        Instant now = now();
        if (retained == null || retained.expiresAt().isAfter(now)
                || !retained.expiresAt().isAfter(now.minus(verificationSettings.expiredVerificationRetention()))) {
            return 0;
        }
        String normalized;
        try {
            normalized = AccountEmail.requireNormalized(email);
        } catch (IllegalArgumentException invalid) {
            return 0;
        }
        if (!normalized.equals(retained.email())) {
            return 0;
        }
        var provider = requireAccounts();
        provider.lockEmail(normalized);
        var renewed = provider.renewExpiredInvitation(normalized, retained.purpose(), retained.invitationId(),
                now, now.minus(verificationSettings.expiredVerificationRetention()),
                now.plus(verificationSettings.invitationTtl()));
        if (renewed.isEmpty()) {
            return 0;
        }
        var outcome = requestEntry(normalized, retained.purpose(), entryNonce, clientIp, null);
        return outcome.error() == null ? resendAfterSeconds(retained.purpose()) : 0;
    }

    @Override
    public boolean consumeInvitation(InvitationCredential credential, String entryNonce, String token) {
        requiresAccountTransaction();
        var candidate = invitationCode(token).orElse(null);
        if (candidate == null || !credential.equals(invitationCredential(candidate))) {
            return false;
        }
        Instant now = now();
        var locked = codes.lock(candidate.id(), now).orElse(null);
        if (locked == null || !credential.equals(invitationCredential(locked))
                || !EntryTokenCodec.same(locked.digest(), candidate.digest())) {
            return false;
        }
        codes.consume(locked.id(), entryDigest(entryNonce), now);
        return true;
    }

    @Override
    public void revokeInvitation(UUID invitationId, Instant now) {
        requiresAccountTransaction();
        codes.revokeInvitation(invitationId, now);
    }

    @Override
    public long resendAfterSeconds(Purpose purpose) {
        return rateLimits.seconds(purpose == Purpose.EMAIL_CHANGE
                ? Bucket.EMAIL_CHANGE_COOLDOWN : Bucket.EMAIL_SEND_COOLDOWN);
    }

    private Optional<AccountVerificationStore.Code> invitationCode(String token) {
        return AccountVerificationCrypto.isInvitationToken(token)
                ? codes.invitation(crypto.invitationDigest(token), now()) : Optional.empty();
    }

    private Optional<AccountVerificationStore.Code> retainedInvitation(String token) {
        return AccountVerificationCrypto.isInvitationToken(token)
                ? codes.invitationIncludingExpired(crypto.invitationDigest(token)) : Optional.empty();
    }

    private static InvitationCredential invitationCredential(AccountVerificationStore.Code row) {
        return new InvitationCredential(row.email(), row.purpose(), row.invitationId());
    }

    @Override
    public boolean consumeEntry(String email, Purpose purpose, UUID invitationId, String entryNonce, String code) {
        requiresAccountTransaction();
        if (purpose != Purpose.REGISTER || invitationId != null) {
            throw new IllegalArgumentException("Invalid entry verification purpose");
        }
        String normalized = AccountEmail.normalize(email);
        String scope = scope(purpose, normalized);
        Instant now = now();
        var preview = codes.current(scope, now);
        if (preview.isEmpty()) {
            return false;
        }
        var selected = preview.get();
        String entryDigest = entryDigest(entryNonce);
        if (!entryProof(selected, invitationId, entryDigest)) {
            return false;
        }
        if (!matches(selected, code)) {
            independent.executeWithoutResult(status -> codes.incrementFailures(selected.id(), now));
            return false;
        }
        var locked = codes.lock(selected.id(), now).orElse(null);
        if (locked == null || !entryProof(locked, invitationId, entryDigest) || !matches(locked, code)) {
            return false;
        }
        codes.consume(locked.id(), entryDigest, now);
        return true;
    }

    @Override
    public void initialInvitation(String email, Purpose purpose, UUID invitationId, Instant expiresAt) {
        requiresAccountTransaction();
        if (purpose != Purpose.INVITE_TEACHER && purpose != Purpose.INVITE_ADMIN) {
            throw new IllegalArgumentException("Invalid invitation purpose");
        }
        String normalized = AccountEmail.normalize(email);
        Instant now = now();
        String scope = scope(purpose, normalized);
        codes.retire(scope, now);
        if (!expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("Invitation expiry must be in the future");
        }
        issueInvitation(UUID.randomUUID(), normalized, purpose, scope, invitationId, expiresAt, now);
    }

    AccountVerificationStore.Outcome requestEntry(String email, Purpose purpose, String nonce, String ip, String key) {
        String digest = entryDigest(nonce);
        String scope = scope(purpose, email);
        Function<Instant, AccountVerificationStore.Outcome> operation = now -> {
            limit("EMAIL_VERIFICATION_RATE_LIMITED", List.of(
                    quota(Bucket.EMAIL_SEND_PURPOSE, purpose + ":" + email),
                    quota(Bucket.EMAIL_SEND_IP, ip),
                    quota(Bucket.EMAIL_SEND_ENTRY, nonce),
                    quota(purpose == Purpose.EMAIL_CHANGE
                            ? Bucket.EMAIL_CHANGE_COOLDOWN : Bucket.EMAIL_SEND_COOLDOWN, email)));
            outbox.openEpoch().orElseThrow(AccountSecurityFailures::unavailable);
            var provider = requireAccounts();
            provider.lockEmail(email);
            Instant expiresAt = now.plus(verificationSettings.emailVerificationTtl());
            UUID id = UUID.randomUUID();
            switch (purpose) {
                case REGISTER -> {
                    if (provider.emailUnavailable(email)) {
                        return emailConflict(provider, email);
                    }
                    codes.retire(scope, now);
                    issue(id, email, purpose, scope, null, null, null, null, digest, expiresAt, now);
                }
                case INVITE_TEACHER, INVITE_ADMIN -> {
                    var invitation = provider.findActiveInvitation(email, purpose)
                            .filter(active -> active.expiresAt().isAfter(now)).orElse(null);
                    if (invitation != null) {
                            codes.retire(scope, now);
                            issueInvitation(id, email, purpose, scope, invitation.invitationId(),
                                    invitation.expiresAt(), now);
                            return new AccountVerificationStore.Outcome(id, null, invitation.expiresAt(), null);
                    }
                }
                case PASSWORD_RESET -> {
                    var account = provider.findByEmail(email).orElse(null);
                    if (account == null) {
                        return AccountVerificationStore.Outcome.failure(AccountSecurityFailures.NOT_REGISTERED);
                    }
                    if (eligible(account)) {
                        codes.retire(scope, now);
                        issue(id, email, purpose, scope, null, account, null, null, digest, expiresAt, now);
                    }
                }
                default -> throw new IllegalArgumentException("Email change uses an authenticated request");
            }
            return new AccountVerificationStore.Outcome(id, null, expiresAt, null);
        };
        return purpose == Purpose.PASSWORD_RESET
                ? idempotent(digest, "REQUEST_PASSWORD_RESET", key, operation, email)
                : transact(() -> operation.apply(now()));
    }

    AccountVerificationStore.Outcome requestEmailChange(AccountSessionService.Actor actor, String newEmail,
            String ip, String key) {
        return idempotent(actor.accountId().toString(), "REQUEST_EMAIL_CHANGE", key, now -> {
            var provider = requireAccounts();
            lockEmails(provider, actor.email(), newEmail);
            var account = lockedActor(provider, actor);
            String currentEmail = account.email();
            if (currentEmail.equals(newEmail)) {
                return AccountVerificationStore.Outcome.failure(UNCHANGED);
            }
            try {
                limit("EMAIL_VERIFICATION_RATE_LIMITED", List.of(
                        quota(Bucket.EMAIL_CHANGE_IP, ip),
                        quota(Bucket.EMAIL_CHANGE_OWNER, actor.accountId().toString()),
                        quota(Bucket.EMAIL_CHANGE_ADDRESS, currentEmail),
                        quota(Bucket.EMAIL_CHANGE_ADDRESS, newEmail),
                        quota(Bucket.EMAIL_CHANGE_COOLDOWN, actor.accountId().toString())));
            } catch (RateLimited failure) {
                return codes.activeEmailChange(account.accountId(), account.credentialVersion(),
                        currentEmail, newEmail, now).orElseThrow(() -> failure).withRetryAfter(failure.retryAfter());
            }
            if (provider.emailUnavailable(newEmail)) {
                return emailConflict(provider, newEmail);
            }
            String scope = scope(Purpose.EMAIL_CHANGE, actor.accountId().toString());
            codes.retire(scope, now);
            UUID pair = UUID.randomUUID();
            UUID oldId = UUID.randomUUID();
            UUID newId = UUID.randomUUID();
            Instant expiresAt = now.plus(verificationSettings.emailVerificationTtl());
            issue(oldId, currentEmail, Purpose.EMAIL_CHANGE, scope, null, account, pair, "OLD", null, expiresAt, now);
            issue(newId, newEmail, Purpose.EMAIL_CHANGE, scope, null, account, pair, "NEW", null, expiresAt, now);
            return new AccountVerificationStore.Outcome(oldId, newId, expiresAt, null);
        }, newEmail);
    }

    void changePassword(AccountSessionService.Actor actor, String currentPassword, String newPassword) {
        transact(() -> {
            var provider = requireAccounts();
            var account = lockedActor(provider, actor);
            if (!provider.currentPasswordMatches(account.accountId(), currentPassword)) {
                throw new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY, "CURRENT_PASSWORD_INVALID",
                        "The current password is incorrect.");
            }
            provider.changePassword(account.accountId(), newPassword);
            revokeAndAudit(account, "PASSWORD_CHANGE", now());
            return null;
        });
    }

    AccountVerificationStore.Outcome reset(String nonce, String ip, String key, UUID verificationId, String code,
            String password) {
        return reset(nonce, ip, key, verificationId, null, code, password);
    }

    AccountVerificationStore.Outcome reset(String nonce, String ip, String key, UUID verificationId, String email,
            String code, String password) {
        String entryDigest = entryDigest(nonce);
        return idempotent(entryDigest, "PASSWORD_RESET", key, now -> {
            var provider = requireAccounts();
            var preview = (verificationId == null ? codes.activePasswordReset(email, entryDigest, now)
                    : codes.read(verificationId, now)).filter(row -> row.purpose() == Purpose.PASSWORD_RESET
                            && entryDigest.equals(row.entryDigest()) && (email == null || email.equals(row.email())))
                    .orElse(null);
            limit("ACCOUNT_ENTRY_RATE_LIMITED", List.of(
                    quota(Bucket.RESET_IP, ip), quota(Bucket.RESET_NONCE, nonce)));
            if (preview == null) {
                return AccountVerificationStore.Outcome.failure(BAD_CODE);
            }
            limit("ACCOUNT_ENTRY_RATE_LIMITED", List.of(quota(Bucket.RESET_EMAIL, preview.email())));
            provider.lockEmail(preview.email());
            var account = provider.lockByEmail(preview.email()).filter(AccountLifecycleSecurity::eligible).orElse(null);
            var round = codes.lock(preview.id(), now).orElse(null);
            if (!resetMatches(round, account, entryDigest, code)) {
                if (resetTarget(round, account, entryDigest)) {
                    codes.incrementFailures(round.id(), now);
                }
                return AccountVerificationStore.Outcome.failure(BAD_CODE);
            }
            codes.consume(round.id(), entryDigest, now);
            provider.changePassword(account.accountId(), password);
            revokeAndAudit(account, "PASSWORD_RESET", now);
            return AccountVerificationStore.Outcome.success();
        }, email == null && verificationId != null
                ? new String[]{verificationId.toString(), code, password}
                : new String[]{Objects.toString(verificationId, ""), Objects.toString(email, ""), code, password});
    }

    AccountVerificationStore.Outcome changeEmail(AccountSessionService.Actor actor, String email, String key,
            UUID oldId, String oldCode, UUID newId, String newCode) {
        try {
            return idempotent(actor.accountId().toString(), "EMAIL_CHANGE", key,
                    now -> applyEmailChange(actor, email, oldId, oldCode, newId, newCode, now),
                    email, Objects.toString(oldId, ""), oldCode, Objects.toString(newId, ""), newCode);
        } catch (DataIntegrityViolationException failure) {
            if (isUniqueViolation(failure)) {
                throw AccountSecurityFailures.result(IN_USE);
            }
            throw AccountSecurityFailures.unavailable();
        }
    }

    private AccountVerificationStore.Outcome applyEmailChange(AccountSessionService.Actor actor, String email,
            UUID oldId, String oldCode, UUID newId, String newCode, Instant now) {
        var provider = requireAccounts();
        lockEmails(provider, actor.email(), email);
        var account = lockedActor(provider, actor);
        limit("ACCOUNT_ENTRY_RATE_LIMITED", List.of(
                quota(Bucket.EMAIL_CHANGE_SUBMIT, account.accountId().toString())));
        if (account.email().equals(email)) {
            return AccountVerificationStore.Outcome.failure(UNCHANGED);
        }
        var rounds = lockedEmailChange(account, email, oldId, newId, now);
        if (rounds == null || !matchesEmailChange(rounds, oldCode, newCode, now)) {
            return AccountVerificationStore.Outcome.failure(BAD_CODE);
        }
        if (provider.emailUnavailable(email)) {
            return emailConflict(provider, email);
        }
        codes.consume(rounds.oldRound().id(), null, now);
        codes.consume(rounds.newRound().id(), null, now);
        provider.changeEmail(account.accountId(), email);
        revokeAndAudit(account, "EMAIL_CHANGE", now);
        return AccountVerificationStore.Outcome.success();
    }

    private EmailChangeRound lockedEmailChange(CredentialState account, String email, UUID oldId, UUID newId,
            Instant now) {
        var recovered = oldId == null && newId == null
                ? codes.activeEmailChange(account.accountId(), account.credentialVersion(), account.email(),
                        email, now).orElse(null) : null;
        UUID oldReference = recovered == null ? oldId : recovered.first();
        UUID newReference = recovered == null ? newId : recovered.second();
        if (oldReference == null || newReference == null || oldReference.equals(newReference)) {
            return null;
        }
        var oldRound = codes.lock(oldReference, now).orElse(null);
        var newRound = codes.lock(newReference, now).orElse(null);
        if (!side(oldRound, account, "OLD", account.email()) || !side(newRound, account, "NEW", email)
                || !oldRound.pair().equals(newRound.pair())) {
            return null;
        }
        return new EmailChangeRound(oldRound, newRound);
    }

    private boolean matchesEmailChange(EmailChangeRound rounds, String oldCode, String newCode, Instant now) {
        boolean oldMatches = matches(rounds.oldRound(), oldCode);
        boolean newMatches = matches(rounds.newRound(), newCode);
        if (!oldMatches) {
            codes.incrementFailures(rounds.oldRound().id(), now);
        }
        if (!newMatches) {
            codes.incrementFailures(rounds.newRound().id(), now);
        }
        return oldMatches && newMatches;
    }

    private record EmailChangeRound(AccountVerificationStore.Code oldRound, AccountVerificationStore.Code newRound) {}

    private AccountVerificationStore.Outcome idempotent(String scope, String operation, String key,
            Function<Instant, AccountVerificationStore.Outcome> action, String... payload) {
        String digest = crypto.digest("idempotency-key", key);
        String fingerprint = crypto.digest("idempotency-input:" + operation, payload);
        return transact(() -> {
            Instant now = now();
            codes.lockRequest(scope, operation, digest);
            var replay = codes.replay(scope, operation, digest, fingerprint, now);
            if (replay.isPresent()) {
                return replay.get();
            }
            var outcome = action.apply(now);
            if (outcome.retryAfter() == null) {
                codes.remember(scope, operation, digest, fingerprint, outcome, now);
            }
            return outcome;
        });
    }

    private void issueInvitation(UUID id, String email, Purpose purpose, String scope, UUID invitation,
            Instant expiresAt, Instant now) {
        String token = crypto.issueInvitationToken();
        codes.create(new AccountVerificationStore.Code(id, email, purpose, scope, invitation, null, null,
                null, null, null, crypto.invitationDigest(token), expiresAt, 0), crypto.protect(id, token), now);
        outbox.record(id, 1, now);
    }

    private void issue(UUID id, String email, Purpose purpose, String scope, UUID invitation,
            CredentialState account, UUID pair, String side, String entry, Instant expiresAt, Instant now) {
        String code = crypto.issueCode();
        codes.create(new AccountVerificationStore.Code(id, email, purpose, scope, invitation,
                account == null ? null : account.accountId(), account == null ? null : account.credentialVersion(),
                pair, side, entry, codeDigest(id, code), expiresAt, 0), crypto.protect(id, code), now);
        outbox.record(id, 1, now);
    }

    private void revokeAndAudit(CredentialState account, String operation, Instant now) {
        revoker.revokeAll(account.accountId());
        codes.audit(account.accountId(), operation, now);
    }

    private static CredentialState lockedActor(AccountSecurityAccounts provider, AccountSessionService.Actor actor) {
        return provider.lockById(actor.accountId()).filter(AccountLifecycleSecurity::eligible).filter(account ->
                account.email().equals(actor.email()) && account.credentialVersion() == actor.credentialVersion())
                .orElseThrow(AccountSecurityFailures::authenticate);
    }

    private static void lockEmails(AccountSecurityAccounts provider, String oldEmail, String newEmail) {
        if (oldEmail.compareTo(newEmail) <= 0) {
            provider.lockEmail(oldEmail);
            if (!oldEmail.equals(newEmail)) {
                provider.lockEmail(newEmail);
            }
        } else {
            provider.lockEmail(newEmail);
            provider.lockEmail(oldEmail);
        }
    }

    private static boolean side(AccountVerificationStore.Code round, CredentialState account, String side,
            String email) {
        return round != null && round.purpose() == Purpose.EMAIL_CHANGE && round.pair() != null
                && side.equals(round.side()) && email.equals(round.email()) && bound(round, account);
    }

    private static boolean resetTarget(AccountVerificationStore.Code round, CredentialState account, String entryDigest) {
        return round != null && account != null && bound(round, account)
                && entryDigest.equals(round.entryDigest()) && round.purpose() == Purpose.PASSWORD_RESET
                && account.email().equals(round.email());
    }

    private boolean resetMatches(AccountVerificationStore.Code round, CredentialState account, String entryDigest,
            String code) {
        return resetTarget(round, account, entryDigest) && matches(round, code);
    }

    private static boolean bound(AccountVerificationStore.Code round, CredentialState account) {
        return account.accountId().equals(round.accountId()) && round.credentialVersion() != null
                && round.credentialVersion() == account.credentialVersion();
    }

    private static AccountVerificationStore.Outcome emailConflict(AccountSecurityAccounts provider, String email) {
        return AccountVerificationStore.Outcome.failure(provider.findByEmail(email).isPresent()
                ? IN_USE : AccountSecurityFailures.INVITATION_CONFLICT);
    }

    private static boolean eligible(CredentialState account) {
        return account.enabled() && account.verified();
    }

    private static boolean entryProof(AccountVerificationStore.Code row, UUID invitation, String entry) {
        return row.failedAttempts() < 5 && Objects.equals(row.invitationId(), invitation)
                && (entry.equals(row.entryDigest()) || row.entryDigest() == null && invitation != null);
    }

    private boolean matches(AccountVerificationStore.Code row, String code) {
        return row.failedAttempts() < 5 && code != null && EntryTokenCodec.same(row.digest(), codeDigest(row.id(), code));
    }

    private String codeDigest(UUID id, String code) {
        return crypto.digest("verification-code", id.toString(), code);
    }

    private String entryDigest(String nonce) {
        return crypto.digest("verification-entry", nonce);
    }

    private String scope(Purpose purpose, String subject) {
        return purpose.name() + ":" + crypto.digest("verification-scope", subject);
    }

    private SessionRedis.TimedQuota quota(Bucket bucket, String subject) {
        var rule = rateLimits.rule(bucket);
        return new SessionRedis.TimedQuota(bucket.name().toLowerCase(java.util.Locale.ROOT) + ":"
                + crypto.digest("rate-key", subject), rule.maximum(), rule.window().toMillis());
    }

    private void limit(String code, List<SessionRedis.TimedQuota> quotas) {
        final long wait;
        try {
            wait = redis.verificationLimit(quotas);
        } catch (SessionAccess.Unavailable failure) {
            throw AccountSecurityFailures.unavailable();
        }
        if (wait > 0) {
            throw new RateLimited(wait, code);
        }
    }

    private AccountSecurityAccounts requireAccounts() {
        var port = accounts.getIfAvailable();
        if (port == null) {
            throw AccountSecurityFailures.unavailable();
        }
        return port;
    }

    private <T> T transact(Supplier<T> action) {
        try {
            return tx.execute(status -> action.get());
        } catch (DataIntegrityViolationException failure) {
            if (isUniqueViolation(failure)) {
                throw failure;
            }
            throw AccountSecurityFailures.unavailable();
        } catch (DataAccessException | TransactionException failure) {
            throw AccountSecurityFailures.unavailable();
        }
    }

    private static boolean isUniqueViolation(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static void requiresAccountTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Email verification requires the owning account transaction");
        }
    }

    private Instant now() {
        return settings.clock().instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
