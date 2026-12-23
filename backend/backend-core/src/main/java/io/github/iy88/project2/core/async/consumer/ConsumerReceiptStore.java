package io.github.iy88.project2.core.async.consumer;

import java.time.Instant;

public interface ConsumerReceiptStore {

    /** Optional fast path only. Concurrent duplicates still require a durable, fenced business claim. */
    default boolean completed(ConsumerReceiptKey key) {
        return false;
    }

    boolean claim(ConsumerReceiptKey key, Instant claimedAt);

    void complete(ConsumerReceiptKey key);
}
