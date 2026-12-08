package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.session.AccountSessionRevoker;
import io.github.iy88.project2.core.security.session.SessionAccess;

import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class AccountSessionRevocation implements AccountSessionRevoker {
    private final SessionGuardStore guards;
    private final SessionRedis redis;
    private final SessionSettings settings;

    public AccountSessionRevocation(SessionGuardStore guards, SessionRedis redis, SessionSettings settings) {
        this.guards = guards;
        this.redis = redis;
        this.settings = settings;
    }

    @Override
    public void revokeAll(UUID accountId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Account session revocation requires an account transaction");
        }
        var digests = guards.revokeAll(accountId, settings.clock().instant().truncatedTo(ChronoUnit.MILLIS));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (String digest : digests) {
                    try {
                        redis.delete(digest);
                    } catch (SessionAccess.Unavailable ignored) {
                        // The database revocation is authoritative; the cached projection also expires.
                    }
                }
            }
        });
    }
}
