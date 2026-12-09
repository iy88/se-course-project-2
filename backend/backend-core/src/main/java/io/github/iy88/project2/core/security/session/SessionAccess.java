package io.github.iy88.project2.core.security.session;

import io.github.iy88.project2.core.security.access.AccessLevel;

import java.util.Optional;
import java.util.UUID;

public interface SessionAccess {
    String SESSION_COOKIE = "__Host-p2_session";
    String CSRF_COOKIE = "__Host-p2_csrf";
    String ENTRY_COOKIE = "__Host-p2_entry";

    // Implementations distinguish an invalid credential from a dependency outage.
    Optional<Identity> resolve(String sessionToken);

    boolean matchesSessionCsrf(String sessionToken, String csrfToken);

    boolean matchesEntryCsrf(String entryToken, String csrfToken);

    record Identity(UUID accountId, AccessLevel accessLevel) { }

    final class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) {
            super(cause);
        }
    }
}
