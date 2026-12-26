package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * One authenticated, watermarked SSE subscription. The instance coordinator fans committed events out
 * into a bounded queue; a writer thread rechecks authorization before private handoff.
 */
public final class SseSession implements AutoCloseable {
    private final BooleanSupplier authenticated;
    private final boolean incremental;
    private final UUID actorId;
    private final UUID sessionId;
    private final UUID guardRef;
    private final SseTransport transport;
    private final QaPorts.QaReadPort reads;
    private final SseReadCoordinator coordinator;
    private final StreamPayloadCodec codec;
    private final SseSettings settings;
    private final Clock clock;
    private final Object stateLock = new Object();
    private final Object wakeMonitor = new Object();
    private final Object writerMonitor = new Object();
    private final ArrayDeque<SseFrame> pending = new ArrayDeque<>();

    private long pendingBytes;
    private volatile long cursorSeq;
    private volatile QaPorts.AccessStamp stamp;
    private long lastHeartbeatAt;
    private volatile boolean closed;
    private boolean resourcesReleased;
    private boolean transportCompleted;

    SseSession(UUID actorId, UUID sessionId, UUID guardRef, SseTransport transport,
            QaPorts.QaReadPort reads, SseReadCoordinator coordinator,
            StreamPayloadCodec codec, SseSettings settings, Clock clock,
            SseCheckpoint view, BooleanSupplier authenticated) {
        this.authenticated = java.util.Objects.requireNonNull(authenticated, "authenticated is required");
        this.actorId = actorId;
        this.sessionId = sessionId;
        this.guardRef = guardRef;
        this.transport = transport;
        this.reads = reads;
        this.coordinator = coordinator;
        this.codec = codec;
        this.settings = settings;
        this.clock = clock;
        this.stamp = view.access();
        this.incremental = view.page() == null;
        long now = clock.millis();
        this.cursorSeq = view.sequence();
        this.lastHeartbeatAt = now;
        SseFrame initial = view.frame(codec);
        pending.add(initial);
        pendingBytes = initial.byteSize();
    }

    public UUID sessionId() {
        return sessionId;
    }

    public boolean isClosed() {
        return closed;
    }

    public boolean isTerminated() {
        synchronized (stateLock) {
            return transportCompleted;
        }
    }

    void wakeProducer() {
        synchronized (wakeMonitor) {
            wakeMonitor.notifyAll();
        }
    }

    public void awaitActivity(Duration timeout) {
        synchronized (wakeMonitor) {
            if (closed) {
                return;
            }
            try {
                wakeMonitor.wait(coordinator.waitMillis(sessionId, Math.max(1, timeout.toMillis())));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void awaitWriter(Duration timeout) {
        synchronized (writerMonitor) {
            if (closed || !pending.isEmpty()) {
                return;
            }
            try {
                writerMonitor.wait(Math.max(1, timeout.toMillis()));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void pump() {
        if (!closed) {
            coordinator.pump(sessionId);
        }
    }

    long cursor() {
        return cursorSeq;
    }

    long deleteRevision() {
        return stamp.deleteRevision();
    }

    void failClosed() {
        synchronized (stateLock) {
            if (!closed) {
                failClosedLocked();
            }
        }
    }

    void accept(long after, StreamReader.Result result) {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            long now = clock.millis();
            if (result.gap() || gaps(result.events(), after)) {
                resnapshotLocked(now);
            } else {
                appendEventsLocked(result.events(), now);
            }
        }
    }

    private void appendEventsLocked(List<StreamEvent> events, long now) {
        for (StreamEvent event : events) {
            if (event.seq() <= cursorSeq) {
                continue;
            }
            if (event.seq() != cursorSeq + 1) {
                resnapshotLocked(now);
                return;
            }
            // Never forward stored path payloads (including pre-pagination rows) to incremental clients.
            SseFrame frame = incremental && StreamEvents.PATH_CHANGED.equals(event.eventType())
                    ? new SseFrame(event.sseId(), StreamEvents.SYNC, "{}", null)
                    : SseFrame.event(event);
            if (!enqueueLocked(frame)) {
                return;
            }
            cursorSeq = event.seq();
        }
    }

    private void resnapshotLocked(long now) {
        SseCheckpoint view;
        SseFrame replacement;
        try {
            view = coordinator.read(() -> authenticated.getAsBoolean()
                    ? SseCheckpoint.read(reads, actorId, sessionId, incremental) : null);
            if (view == null || !view.ownedBy(actorId) || view.sequence() < cursorSeq
                    || view.access().deleteRevision() != stamp.deleteRevision()) {
                failClosedLocked();
                return;
            }
            replacement = view.frame(codec);
        } catch (RuntimeException failure) {
            failClosedLocked();
            return;
        }
        discardPendingLocked();
        pending.add(replacement);
        pendingBytes = replacement.byteSize();
        cursorSeq = view.sequence();
        stamp = view.access();
        lastHeartbeatAt = now;
        notifyWriter();
    }

    private boolean enqueueLocked(SseFrame frame) {
        int size = frame.byteSize();
        if (pendingBytes + size > settings.maxPendingBytes()) {
            failClosedLocked();
            return false;
        }
        pending.add(frame);
        pendingBytes += size;
        notifyWriter();
        return true;
    }

    /** Sends queued frames, revalidating identity and delete watermark before private data. */
    public void drain() {
        while (true) {
            SseFrame frame = acquireNextFrame();
            if (frame == null) {
                return;
            }
            if (!sendFrame(frame)) {
                return;
            }
        }
    }

    private SseFrame acquireNextFrame() {
        while (true) {
            synchronized (stateLock) {
                if (transportCompleted) {
                    return null;
                }
                if (pending.isEmpty()) {
                    return idleFrameLocked();
                }
                SseFrame frame = pollNextFrameLocked();
                if (frame != null) {
                    return frame;
                }
            }
        }
    }

    private SseFrame idleFrameLocked() {
        if (closed) {
            completeTransportLocked(null);
            return null;
        }
        long now = clock.millis();
        if (now - lastHeartbeatAt >= settings.heartbeat().toMillis()) {
            if (!validateAccessLocked()) {
                failClosedLocked();
                return pending.poll();
            }
            lastHeartbeatAt = now;
            return SseFrame.heartbeat();
        }
        return null;
    }

    private SseFrame pollNextFrameLocked() {
        SseFrame head = pending.peek();
        if (head.carriesPrivateData()) {
            if (!validateAccessLocked()) {
                failClosedLocked();
                return null;
            }
        }
        SseFrame frame = pending.poll();
        pendingBytes = Math.max(0, pendingBytes - frame.byteSize());
        lastHeartbeatAt = clock.millis();
        return frame;
    }

    private boolean sendFrame(SseFrame frame) {
        try {
            transport.send(frame);
        } catch (RuntimeException failure) {
            terminateTransportFailure(failure);
            return false;
        }
        synchronized (stateLock) {
            if (closed && pending.isEmpty()) {
                completeTransportLocked(null);
                return false;
            }
        }
        return true;
    }

    @Override
    public void close() {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            closed = true;
            discardPendingLocked();
            releaseResourcesLocked();
            notifyWriter();
        }
    }

    private void failClosedLocked() {
        if (closed && pending.isEmpty()) {
            completeTransportLocked(null);
            return;
        }
        discardPendingLocked();
        SseFrame closeFrame = SseFrame.subscriptionClosed();
        pending.add(closeFrame);
        pendingBytes = closeFrame.byteSize();
        closed = true;
        releaseResourcesLocked();
        notifyWriter();
        synchronized (wakeMonitor) {
            wakeMonitor.notifyAll();
        }
    }

    private void terminateTransportFailure(Throwable failure) {
        synchronized (stateLock) {
            closed = true;
            discardPendingLocked();
            releaseResourcesLocked();
            completeTransportLocked(failure);
        }
    }

    private void completeTransportLocked(Throwable failure) {
        if (transportCompleted) {
            return;
        }
        transportCompleted = true;
        try {
            if (failure == null) {
                transport.complete();
            } else {
                transport.completeWithError(failure);
            }
        } catch (RuntimeException ignored) {
            // The connection is already being closed.
        }
    }

    private void releaseResourcesLocked() {
        if (resourcesReleased) {
            return;
        }
        resourcesReleased = true;
        try {
            coordinator.leave(this);
            wakeProducer();
        } catch (RuntimeException ignored) {
            // Subscription cleanup is best effort.
        }
    }

    private boolean validateAccessLocked() {
        QaPorts.AccessStamp current;
        try {
            current = coordinator.read(() -> authenticated.getAsBoolean()
                    ? reads.authorizeSubscription(actorId, sessionId, guardRef) : null);
        } catch (RuntimeException failure) {
            return false;
        }
        if (current == null || !actorId.equals(current.ownerId())
                || current.deleteRevision() != stamp.deleteRevision()) {
            return false;
        }
        stamp = current;
        return true;
    }

    private void discardPendingLocked() {
        pending.clear();
        pendingBytes = 0;
    }

    private void notifyWriter() {
        synchronized (writerMonitor) {
            writerMonitor.notifyAll();
        }
    }

    private static boolean gaps(java.util.List<StreamEvent> events, long cursor) {
        long expected = cursor + 1;
        for (StreamEvent event : events) {
            if (event.seq() != expected) {
                return true;
            }
            expected++;
        }
        return false;
    }
}
