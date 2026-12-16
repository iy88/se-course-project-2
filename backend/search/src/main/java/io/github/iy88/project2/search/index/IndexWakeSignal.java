package io.github.iy88.project2.search.index;

import java.time.Instant;

/** Wake boundary from durable index writes to the worker scheduler. */
public interface IndexWakeSignal {
    IndexWakeSignal NONE = new IndexWakeSignal() {
        @Override
        public void wake() {
        }

        @Override
        public void wakeAt(Instant dueAt) {
        }
    };

    void wake();

    void wakeAt(Instant dueAt);
}
