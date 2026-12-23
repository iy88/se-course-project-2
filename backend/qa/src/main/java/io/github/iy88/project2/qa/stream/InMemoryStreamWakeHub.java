package io.github.iy88.project2.qa.stream;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Coalescing-free local wake fan-out; readers still verify every hint against PostgreSQL. */
public final class InMemoryStreamWakeHub implements StreamWakeHub {
    private final Map<UUID, List<Listener>> listeners = new ConcurrentHashMap<>();

    @Override
    public Subscription subscribe(UUID sessionId, Listener listener) {
        List<Listener> sessionListeners = listeners.computeIfAbsent(sessionId,
                ignored -> new CopyOnWriteArrayList<>());
        sessionListeners.add(listener);
        return () -> {
            sessionListeners.remove(listener);
            if (sessionListeners.isEmpty()) {
                listeners.remove(sessionId, sessionListeners);
            }
        };
    }

    @Override
    public void signal(UUID sessionId, long throughSeq) {
        List<Listener> sessionListeners = listeners.get(sessionId);
        if (sessionListeners == null) {
            return;
        }
        for (Listener listener : sessionListeners) {
            try {
                listener.onWake(sessionId, throughSeq);
            } catch (RuntimeException ignored) {
                // One broken subscriber must not block other sessions on the instance.
            }
        }
    }
}
