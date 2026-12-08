package io.github.iy88.project2.account.testsupport;

import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.core.security.session.SessionAccess;

import java.util.Optional;

/** Exposes the real session/entry checks to the HTTP security interceptor. */
public final class SessionAccessAdapter implements SessionAccess {
    private final AccountSessionService sessions;

    public SessionAccessAdapter(AccountSessionService sessions) {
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
