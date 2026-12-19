package io.github.iy88.project2.qa.stream;

import java.util.UUID;

/** In-instance fan-out for session wake hints. */
public interface StreamWakeHub {
    Subscription subscribe(UUID sessionId, Listener listener);

    void signal(UUID sessionId, long throughSeq);

    @FunctionalInterface
    interface Listener {
        void onWake(UUID sessionId, long throughSeq);
    }

    @FunctionalInterface
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }
}
