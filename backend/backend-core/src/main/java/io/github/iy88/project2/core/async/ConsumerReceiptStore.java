package io.github.iy88.project2.core.async;

import java.time.Instant;

public interface ConsumerReceiptStore {

    boolean claim(ConsumerReceiptKey key, Instant claimedAt);

    void complete(ConsumerReceiptKey key);
}
