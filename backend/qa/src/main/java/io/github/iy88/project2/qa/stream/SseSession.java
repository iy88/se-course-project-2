package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * One authenticated, watermarked SSE subscription. A producer thread catches up from PostgreSQL
 * into a bounded queue; a writer thread rechecks authorization and lease before private handoff.
 */
public final class SseSession implements AutoCloseable {
    private final BooleanSupplier authenticated;
    private final UUID actorId;
    private final UUID sessionId;
    private final UUID guardRef;
    private final SseTransport transport;
    private final QaPorts.QaReadPort reads;
    private final StreamReader stream;
    private final SseLeaseGroup leases;
    private final StreamPayloadCodec codec;
    private final SseSettings settings;
    private final Clock clock;
    private final StreamWakeHub.Subscription wakeSubscription;
    private final Object stateLock = new Object();
    private final Object wakeMonitor = new Object();
    private final Object writerMonitor = new Object();
    private final ArrayDeque<SseFrame> pending = new ArrayDeque<>();

    private long pendingBytes;
    private long cursorSeq;
    private QaPorts.AccessStamp stamp;
    private long lastHeartbeatAt;
    private long lastCatchupAt;
    private long nextLeaseRenewalAt;
    private volatile boolean dirty;
    private volatile boolean closed;
    private boolean resourcesReleased;
    private boolean transportCompleted;

    SseSession(UUID actorId, UUID sessionId, UUID guardRef, SseTransport transport,
            QaPorts.QaReadPort reads, StreamReader stream, StreamWakeHub wakeHub,
            SseLeaseGroup leases, StreamPayloadCodec codec, SseSettings settings, Clock clock,
            QaViews.SessionSnapshot snapshot, QaPorts.AccessStamp stamp,
            BooleanSupplier authenticated) {
        this.authenticated = java.util.Objects.requireNonNull(authenticated, "authenticated is required");
        this.actorId = actorId;
        this.sessionId = sessionId;
        this.guardRef = guardRef;
        this.transport = transport;
        this.reads = reads;
        this.stream = stream;
        this.leases = leases;
        this.codec = codec;
        this.settings = settings;
        this.clock = clock;
        this.stamp = stamp;
        long now = clock.millis();
        this.cursorSeq = parseThrough(snapshot.throughSeq());
        this.lastHeartbeatAt = now;
        this.nextLeaseRenewalAt = now + settings.leaseRenewalInterval().toMillis();
        this.wakeSubscription = wakeHub.subscribe(sessionId, (wokenSession, throughSeq) -> {
            if (this.sessionId.equals(wokenSession)) {
                dirty = true;
                synchronized (wakeMonitor) {
                    wakeMonitor.notifyAll();
                }
            }
        });
        String snapshotJson = codec.write(snapshot);
        SseFrame initial = SseFrame.snapshot(cursorSeq, snapshotJson);
        pending.add(initial);
        pendingBytes = initial.byteSize();
        dirty = true;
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

    public void signalWake(UUID sessionId, long throughSeq) {
        if (!this.sessionId.equals(sessionId)) {
            return;
        }
        dirty = true;
        synchronized (wakeMonitor) {
            wakeMonitor.notifyAll();
        }
    }

    public void awaitActivity(Duration timeout) {
        synchronized (wakeMonitor) {
            if (closed || dirty) {
                return;
            }
            try {
                wakeMonitor.wait(Math.max(1, timeout.toMillis()));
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

    /** Reads committed events after the cursor into the bounded queue. */
    public void pump() {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            long now = clock.millis();
            if (!renewLeaseIfDueLocked(now)) {
                failClosedLocked();
                return;
            }
            if (!catchupDue(now)) {
                return;
            }
            dirty = false;
            catchUpLocked(now);
        }
    }

    private boolean renewLeaseIfDueLocked(long now) {
        if (now < nextLeaseRenewalAt) {
            return true;
        }
        if (!renewLeaseLocked()) {
            return false;
        }
        nextLeaseRenewalAt = now + settings.leaseRenewalInterval().toMillis();
        return true;
    }

    private boolean catchupDue(long now) {
        return dirty || now - lastCatchupAt >= settings.fallbackCatchupInterval().toMillis();
    }

    private void catchUpLocked(long now) {
        if (!validateAccessLocked()) {
            failClosedLocked();
            return;
        }
        lastCatchupAt = now;
        StreamReader.Result result;
        try {
            result = stream.readAfter(sessionId, cursorSeq, settings.catchupLimit(),
                    stamp.deleteRevision());
        } catch (RuntimeException failure) {
            failClosedLocked();
            return;
        }
        if (result.gap() || gaps(result.events(), cursorSeq)) {
            resnapshotLocked(now);
            return;
        }
        appendEventsLocked(result.events(), now);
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
            if (!enqueueLocked(SseFrame.event(event))) {
                return;
            }
            cursorSeq = event.seq();
        }
    }

    private void resnapshotLocked(long now) {
        if (!authenticated.getAsBoolean()) {
            failClosedLocked();
            return;
        }
        QaPorts.ConsistentSnapshot view;
        try {
            view = reads.readConsistentSnapshot(actorId, sessionId, null);
        } catch (RuntimeException failure) {
            failClosedLocked();
            return;
        }
        if (view == null || view.snapshot() == null || view.access() == null
                || !actorId.equals(view.ownerId())
                || view.deleteRevision() != stamp.deleteRevision()) {
            failClosedLocked();
            return;
        }
        QaViews.SessionSnapshot snapshot = view.snapshot();
        String json;
        try {
            json = codec.write(snapshot);
        } catch (RuntimeException failure) {
            failClosedLocked();
            return;
        }
        long through = view.throughSeq();
        if (through < cursorSeq) {
            failClosedLocked();
            return;
        }
        discardPendingLocked();
        SseFrame replacement = SseFrame.snapshot(through, json);
        pending.add(replacement);
        pendingBytes = replacement.byteSize();
        cursorSeq = through;
        stamp = view.access();
        lastHeartbeatAt = now;
        lastCatchupAt = now;
        dirty = false;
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

    /** Sends queued frames, revalidating identity, delete watermark, and lease before private data. */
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
            lastHeartbeatAt = now;
            return SseFrame.heartbeat();
        }
        return null;
    }

    private SseFrame pollNextFrameLocked() {
        SseFrame head = pending.peek();
        if (head.carriesPrivateData()) {
            if (!validateAccessLocked() || !renewLeaseLocked()) {
                failClosedLocked();
                return null;
            }
            nextLeaseRenewalAt = clock.millis() + settings.leaseRenewalInterval().toMillis();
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
            wakeSubscription.close();
        } catch (RuntimeException ignored) {
            // Subscription cleanup is best effort.
        }
        try {
            leases.release();
        } catch (RuntimeException ignored) {
            // The lease TTL bounds orphaned entries.
        }
    }

    private boolean validateAccessLocked() {
        QaPorts.AccessStamp current;
        try {
            if (!authenticated.getAsBoolean()) {
                return false;
            }
            current = reads.authorizeSubscription(actorId, sessionId, guardRef);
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

    private boolean renewLeaseLocked() {
        try {
            return leases.renew();
        } catch (RuntimeException failure) {
            return false;
        }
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

    private static long parseThrough(String throughSeq) {
        if (throughSeq == null || throughSeq.isBlank()) {
            return 0;
        }
        long value = Long.parseLong(throughSeq);
        if (value < 0) {
            throw new IllegalArgumentException("throughSeq must not be negative");
        }
        return value;
    }
}
