package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Opens authenticated SSE subscriptions from a consistent, authorized snapshot. */
public final class SseSubscriptionService {
    private final Supplier<QaPorts.QaReadPort> reads;
    private final SseReadCoordinator coordinator;
    private final StreamPayloadCodec codec;
    private final SseSettings settings;
    private final Clock clock;

    public SseSubscriptionService(QaPorts.QaReadPort reads, StreamReader stream, StreamWakeHub wakeHub,
            SseSettings settings, StreamPayloadCodec codec, Clock clock) {
        this(() -> Objects.requireNonNull(reads, "reads is required"), stream, wakeHub, settings, codec, clock);
    }

    public SseSubscriptionService(Supplier<QaPorts.QaReadPort> reads, StreamReader stream,
            StreamWakeHub wakeHub, SseSettings settings, StreamPayloadCodec codec, Clock clock) {
        this.reads = Objects.requireNonNull(reads, "reads is required");
        Objects.requireNonNull(stream, "stream is required");
        Objects.requireNonNull(wakeHub, "wakeHub is required");
        this.codec = Objects.requireNonNull(codec, "codec is required");
        this.settings = Objects.requireNonNull(settings, "settings is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
        coordinator = new SseReadCoordinator(stream, wakeHub, settings, clock);
    }

    public SseSession open(UUID actorId, UUID sessionId, SseTransport transport) {
        return open(actorId, sessionId, transport, () -> true);
    }

    public SseSession open(UUID actorId, UUID sessionId, SseTransport transport,
            BooleanSupplier authenticated) {
        return open(actorId, sessionId, transport, authenticated, false);
    }

    public SseSession open(UUID actorId, UUID sessionId, SseTransport transport,
            BooleanSupplier authenticated, boolean incremental) {
        Objects.requireNonNull(actorId, "actorId is required");
        Objects.requireNonNull(sessionId, "sessionId is required");
        Objects.requireNonNull(transport, "transport is required");
        Objects.requireNonNull(authenticated, "authenticated is required");
        QaPorts.QaReadPort readPort = reads.get();
        UUID guardRef = UUID.randomUUID();
        SseCheckpoint view;
        try {
            view = coordinator.read(() -> SseCheckpoint.read(readPort, actorId, sessionId, incremental));
        } catch (RuntimeException failure) {
            if (failure instanceof QaFailure qaFailure
                    && qaFailure.status() == 404 && "QA_NOT_FOUND".equals(qaFailure.code())) {
                throw new StreamException(StreamException.Code.ACCESS_DENIED, "subscription is not authorized", failure);
            }
            throw new StreamException(StreamException.Code.SUBSCRIPTION_UNAVAILABLE,
                    "subscription authorization is unavailable", failure);
        }
        if (view == null || !view.ownedBy(actorId)) {
            throw new StreamException(StreamException.Code.ACCESS_DENIED, "subscription is not authorized");
        }
        var session = new SseSession(actorId, sessionId, guardRef, transport, readPort, coordinator,
                codec, settings, clock, view, authenticated);
        coordinator.join(session);
        return session;
    }
}
