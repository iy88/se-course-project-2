package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Opens authenticated SSE subscriptions after acquiring a cross-instance connection lease. */
public final class SseSubscriptionService {
    private final Supplier<QaPorts.QaReadPort> reads;
    private final StreamReader stream;
    private final StreamWakeHub wakeHub;
    private final SseConnectionLease leases;
    private final StreamPayloadCodec codec;
    private final SseSettings settings;
    private final Clock clock;

    public SseSubscriptionService(QaPorts.QaReadPort reads, StreamReader stream, StreamWakeHub wakeHub,
            SseConnectionLease leases, StreamPayloadCodec codec, SseSettings settings, Clock clock) {
        this(() -> Objects.requireNonNull(reads, "reads is required"), stream, wakeHub, leases, codec,
                settings, clock);
    }

    public SseSubscriptionService(Supplier<QaPorts.QaReadPort> reads, StreamReader stream,
            StreamWakeHub wakeHub, SseConnectionLease leases, StreamPayloadCodec codec,
            SseSettings settings, Clock clock) {
        this.reads = Objects.requireNonNull(reads, "reads is required");
        this.stream = Objects.requireNonNull(stream, "stream is required");
        this.wakeHub = Objects.requireNonNull(wakeHub, "wakeHub is required");
        this.leases = Objects.requireNonNull(leases, "leases is required");
        this.codec = Objects.requireNonNull(codec, "codec is required");
        this.settings = Objects.requireNonNull(settings, "settings is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    public SseSession open(UUID actorId, UUID accountId, UUID sessionId, SseTransport transport) {
        return open(actorId, accountId, sessionId, transport, () -> true);
    }

    public SseSession open(UUID actorId, UUID accountId, UUID sessionId, SseTransport transport,
            BooleanSupplier authenticated) {
        Objects.requireNonNull(actorId, "actorId is required");
        Objects.requireNonNull(accountId, "accountId is required");
        Objects.requireNonNull(sessionId, "sessionId is required");
        Objects.requireNonNull(transport, "transport is required");
        Objects.requireNonNull(authenticated, "authenticated is required");
        QaPorts.QaReadPort readPort = reads.get();
        UUID guardRef = UUID.randomUUID();
        QaViews.SessionSnapshot snapshot = readPort.readOwnedSnapshot(actorId, sessionId, null);
        QaPorts.AccessStamp stamp;
        try {
            stamp = readPort.authorizeSubscription(actorId, sessionId, guardRef);
        } catch (RuntimeException failure) {
            throw new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                    "subscription authorization is unavailable", failure);
        }
        if (stamp == null || !actorId.equals(stamp.ownerId())) {
            throw new StreamException(StreamException.Code.ACCESS_DENIED, "subscription is not authorized");
        }
        Optional<String> token;
        try {
            token = leases.acquire(accountId, settings.leaseTtl(), settings.maxConnectionsPerAccount());
        } catch (StreamException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                    "connection lease store is unavailable", failure);
        }
        if (token == null || token.isEmpty()) {
            throw new StreamException(StreamException.Code.CONNECTION_LIMITED,
                    "account SSE connection limit reached");
        }
        final QaPorts.QaReadPort resolvedReads = readPort;
        try {
            return new SseSession(actorId, accountId, sessionId, guardRef, token.get(), transport,
                    resolvedReads, stream, wakeHub, leases, codec, settings, clock, snapshot, stamp,
                    authenticated);
        } catch (RuntimeException failure) {
            releaseQuietly(accountId, token.get());
            throw failure;
        }
    }

    private void releaseQuietly(UUID accountId, String token) {
        try {
            leases.release(accountId, token);
        } catch (RuntimeException ignored) {
            // The lease expires on its own.
        }
    }
}
