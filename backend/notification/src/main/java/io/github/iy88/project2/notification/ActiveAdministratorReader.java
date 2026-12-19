package io.github.iy88.project2.notification;

import java.util.Set;
import java.util.UUID;

/** Resolves the current enabled administrators once inside a business transaction. */
public interface ActiveAdministratorReader {

    Set<UUID> listActiveAdministratorIds();

    /** Signals that the account directory could not be read; an empty result is different. */
    final class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) {
            super(cause);
        }
    }
}
