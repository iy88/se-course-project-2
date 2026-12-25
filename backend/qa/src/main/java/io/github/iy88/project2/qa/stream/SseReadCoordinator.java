package io.github.iy88.project2.qa.stream;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** Per API instance. Only committed events are shared, never snapshots or authorization results. */
final class SseReadCoordinator {
    private final Map<UUID, Group> groups = new ConcurrentHashMap<>();
    private final StreamReader reader;
    private final StreamWakeHub hub;
    private final SseSettings settings;
    private final Clock clock;
    private final Semaphore permits;

    SseReadCoordinator(StreamReader reader, StreamWakeHub hub, SseSettings settings, Clock clock) {
        this.reader = reader;
        this.hub = hub;
        this.settings = settings;
        this.clock = clock;
        permits = new Semaphore(settings.maxConcurrentReads(), true);
    }

    <T> T read(Supplier<T> query) {
        try {
            if (!permits.tryAcquire(1, TimeUnit.SECONDS)) {
                throw new StreamException(StreamException.Code.SUBSCRIPTION_UNAVAILABLE, "SSE read capacity busy");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new StreamException(StreamException.Code.SUBSCRIPTION_UNAVAILABLE, "SSE read interrupted");
        }
        try {
            return query.get();
        } finally {
            permits.release();
        }
    }

    void join(SseSession member) {
        groups.compute(member.sessionId(), (id, current) -> {
            Group group = current == null ? new Group(id) : current;
            group.members.add(member);
            group.dirty.set(true); // Close the race between snapshot acquisition and registration.
            return group;
        });
    }

    void leave(SseSession member) {
        groups.computeIfPresent(member.sessionId(), (id, group) -> {
            group.members.remove(member);
            if (!group.members.isEmpty()) {
                if (group.dirty.get()) {
                    group.wakeProducer();
                }
                return group;
            }
            group.subscription.close();
            return null;
        });
    }

    void pump(UUID id) {
        var group = groups.get(id);
        if (group != null) {
            group.pump(id);
        }
    }

    long waitMillis(UUID id, long maximum) {
        var group = groups.get(id);
        if (group == null || group.reading.get()) {
            return maximum;
        }
        long now = clock.millis();
        long due = group.dirty.get() ? group.retryAt : group.nextCheck;
        return Math.max(1, Math.min(maximum, due - now));
    }

    private final class Group {
        private final Set<SseSession> members = ConcurrentHashMap.newKeySet();
        // The local publisher also receives its own Redis notification for the same commit.
        private final AtomicLong lastHint = new AtomicLong(-1);
        private final AtomicBoolean dirty = new AtomicBoolean(true);
        private final AtomicBoolean reading = new AtomicBoolean();
        private final StreamWakeHub.Subscription subscription;
        private volatile long nextCheck;
        private volatile long retryAt;

        Group(UUID id) {
            subscription = hub.subscribe(id, (session, through) -> {
                if (session.equals(id) && lastHint.getAndSet(through) != through) {
                    dirty.set(true);
                    wakeProducer();
                }
            });
        }

        private void wakeProducer() {
            members.stream().findFirst().ifPresent(SseSession::wakeProducer);
        }

        void pump(UUID id) {
            if (!reading.compareAndSet(false, true)) {
                return;
            }
            try {
                long now = clock.millis();
                if (now < retryAt || (!dirty.get() && now < nextCheck)) {
                    return;
                }
                dirty.set(false);
                var subscribers = List.copyOf(members);
                if (!subscribers.isEmpty()) {
                    catchUp(id, subscribers);
                }
            } finally {
                reading.set(false);
                if (dirty.get() && clock.millis() >= retryAt) {
                    wakeProducer();
                }
            }
        }

        private void catchUp(UUID id, List<SseSession> subscribers) {
            var earliest = subscribers.stream().min(java.util.Comparator.comparingLong(SseSession::cursor))
                    .orElseThrow();
            long cursor = earliest.cursor();
            StreamReader.Result batch;
            try {
                batch = read(() -> reader.readAfter(id, cursor, settings.catchupLimit(), earliest.deleteRevision()));
            } catch (StreamException busy) {
                if (busy.code() != StreamException.Code.SUBSCRIPTION_UNAVAILABLE) {
                    subscribers.forEach(SseSession::failClosed);
                    return;
                }
                retryAt = clock.millis() + 250;
                dirty.set(true);
                return;
            } catch (RuntimeException failure) {
                subscribers.forEach(SseSession::failClosed);
                return;
            }
            long interval = settings.fallbackCatchupInterval().toMillis();
            nextCheck = clock.millis() + interval - ThreadLocalRandom.current().nextLong(interval / 10 + 1);
            for (var member : subscribers) {
                member.accept(cursor, batch);
            }
            if (!batch.gap() && batch.events().size() >= settings.catchupLimit()) {
                dirty.set(true);
            }
        }
    }
}
