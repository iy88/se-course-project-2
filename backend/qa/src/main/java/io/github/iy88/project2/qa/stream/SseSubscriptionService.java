package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Opens authenticated SSE subscriptions after acquiring scoped cross-instance leases. */
public final class SseSubscriptionService {
    private final Supplier<QaPorts.QaReadPort> reads;
    private final StreamReader stream;
    private final StreamWakeHub wakeHub;
    private final QaPorts.StreamLeasePort scopedLeases;
    private final UUID instanceId;
    private final StreamPayloadCodec codec;
    private final SseSettings settings;
    private final Clock clock;

    public SseSubscriptionService(QaPorts.QaReadPort reads, StreamReader stream, StreamWakeHub wakeHub,
            QaPorts.StreamLeasePort leases, UUID instanceId, SseSettings settings,
            StreamPayloadCodec codec, Clock clock) {
        this(() -> Objects.requireNonNull(reads, "reads is required"), stream, wakeHub, leases,
                instanceId, settings, codec, clock);
    }

    public SseSubscriptionService(Supplier<QaPorts.QaReadPort> reads, StreamReader stream,
            StreamWakeHub wakeHub, QaPorts.StreamLeasePort leases, UUID instanceId,
            SseSettings settings, StreamPayloadCodec codec, Clock clock) {
        this.reads = Objects.requireNonNull(reads, "reads is required");
        this.stream = Objects.requireNonNull(stream, "stream is required");
        this.wakeHub = Objects.requireNonNull(wakeHub, "wakeHub is required");
        this.scopedLeases = Objects.requireNonNull(leases, "leases is required");
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId is required");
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
        QaPorts.ConsistentSnapshot view;
        try {
            view = readPort.readConsistentSnapshot(actorId, sessionId, null);
        } catch (RuntimeException failure) {
            if (failure instanceof QaFailure qaFailure
                    && qaFailure.status() == 404 && "QA_NOT_FOUND".equals(qaFailure.code())) {
                throw new StreamException(StreamException.Code.ACCESS_DENIED, "subscription is not authorized", failure);
            }
            throw new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                    "subscription authorization is unavailable", failure);
        }
        if (view == null || view.snapshot() == null || view.access() == null
                || !actorId.equals(view.ownerId())) {
            throw new StreamException(StreamException.Code.ACCESS_DENIED, "subscription is not authorized");
        }
        QaViews.SessionSnapshot snapshot = view.snapshot();
        QaPorts.AccessStamp stamp = view.access();
        SseLeaseGroup group = acquireGroup(accountId, sessionId);
        try {
            return new SseSession(actorId, sessionId, guardRef, transport, readPort, stream, wakeHub,
                    group, codec, settings, clock, snapshot, stamp, authenticated);
        } catch (RuntimeException failure) {
            releaseQuietly(group);
            throw failure;
        }
    }

    private SseLeaseGroup acquireGroup(UUID accountId, UUID sessionId) {
        List<QaPorts.StreamLease> acquired = new ArrayList<>(3);
        try {
            acquire(acquired, QaPorts.StreamLeaseKind.USER, accountId,
                    settings.maxConnectionsPerAccount());
            acquire(acquired, QaPorts.StreamLeaseKind.SESSION, sessionId,
                    settings.maxConnectionsPerSession());
            acquire(acquired, QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                    settings.maxConnectionsPerInstance());
        } catch (RuntimeException failure) {
            releaseScopedQuietly(acquired);
            throw failure;
        }
        return new SseLeaseGroup() {
            @Override
            public boolean renew() {
                try {
                    return scopedLeases.renewAll(List.copyOf(acquired), settings.leaseTtl());
                } catch (RuntimeException failure) {
                    return false;
                }
            }

            @Override
            public void release() {
                releaseScopedQuietly(acquired);
            }
        };
    }

    private void acquire(List<QaPorts.StreamLease> acquired, QaPorts.StreamLeaseKind kind,
            UUID subjectId, int maximumConnections) {
        Optional<QaPorts.StreamLease> lease;
        try {
            lease = scopedLeases.acquire(kind, subjectId, settings.leaseTtl(), maximumConnections);
        } catch (StreamException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                    "connection lease store is unavailable", failure);
        }
        if (lease == null || lease.isEmpty()) {
            throw new StreamException(StreamException.Code.CONNECTION_LIMITED,
                    kind + " SSE connection limit reached");
        }
        acquired.add(lease.get());
    }

    private void releaseScopedQuietly(List<QaPorts.StreamLease> leases) {
        for (QaPorts.StreamLease lease : leases) {
            try {
                scopedLeases.release(lease.kind(), lease.subjectId(), lease.token());
            } catch (RuntimeException ignored) {
                // The lease TTL bounds orphaned entries.
            }
        }
    }

    private void releaseQuietly(SseLeaseGroup group) {
        try {
            group.release();
        } catch (RuntimeException ignored) {
            // The lease expires on its own.
        }
    }
}
