package io.github.iy88.project2.account.session;

import io.github.iy88.project2.core.security.session.SessionAccess;

import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
class AccountSessionAccess implements SessionAccess {
    private final AccountSessionService sessions;

    AccountSessionAccess(AccountSessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    public Optional<Identity> resolve(String sessionToken) {
        return sessions.resolve(sessionToken);
    }

    @Override
    public boolean matchesSessionCsrf(String sessionToken, String csrfToken) {
        return sessions.matchesSessionCsrf(sessionToken, csrfToken);
    }

    @Override
    public boolean matchesEntryCsrf(String entryToken, String csrfToken) {
        return sessions.matchesEntryCsrf(entryToken, csrfToken);
    }
}
