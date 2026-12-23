package io.github.iy88.project2.llm;

import io.reactivex.Flowable;
import io.reactivex.Scheduler;
import java.util.concurrent.TimeUnit;

/** Only decoded, non-empty thinking or answer deltas count, never SSE comments or usage frames. */
final class StreamProgress {
    private final Scheduler timer;
    private final long idleMillis;
    private final long tickMillis;
    private volatile long expires;
    private volatile boolean started;

    StreamProgress(Scheduler timer, long firstMillis, long idleMillis) {
        this.timer = timer;
        this.idleMillis = idleMillis;
        tickMillis = Math.max(1, Math.min(1000, Math.min(firstMillis, idleMillis) / 10));
        expires = now() + firstMillis;
    }

    private long now() {
        return timer.now(TimeUnit.MILLISECONDS);
    }

    void advanced() {
        expires = now() + idleMillis;
        started = true;
    }

    <T> Flowable<T> watch(Flowable<T> events) {
        return events.takeUntil(Flowable.interval(tickMillis, TimeUnit.MILLISECONDS, timer)
                .filter(tick -> now() >= expires)
                .map(tick -> {
                    throw new Stalled(started);
                }));
    }

    static final class Stalled extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        Stalled(boolean started) {
            super(started ? "GENERATION_IDLE_TIMEOUT" : "GENERATION_FIRST_RESPONSE_TIMEOUT");
        }
    }
}
