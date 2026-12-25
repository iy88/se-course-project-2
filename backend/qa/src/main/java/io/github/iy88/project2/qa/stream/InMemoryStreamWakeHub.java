package io.github.iy88.project2.qa.stream;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Local wake hints. Registration and last-listener removal are atomic for each session. */
public final class InMemoryStreamWakeHub implements StreamWakeHub {
    private final Map<UUID, List<Listener>> listeners = new ConcurrentHashMap<>();

    @Override
    public Subscription subscribe(UUID sessionId, Listener listener) {
        listeners.compute(sessionId, (id, existing) -> {
            List<Listener> current = existing == null ? new CopyOnWriteArrayList<>() : existing;
            current.add(listener);
            return current;
        });
        return () -> listeners.computeIfPresent(sessionId, (id, current) -> {
            current.remove(listener);
            return current.isEmpty() ? null : current;
        });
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
