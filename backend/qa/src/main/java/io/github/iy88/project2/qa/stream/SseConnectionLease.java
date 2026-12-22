package io.github.iy88.project2.qa.stream;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Cross-instance account connection lease store. */
public interface SseConnectionLease {
    Optional<String> acquire(UUID accountId, Duration ttl, int maximumConnections);

    boolean renew(UUID accountId, String token, Duration ttl);

    void release(UUID accountId, String token);
}
