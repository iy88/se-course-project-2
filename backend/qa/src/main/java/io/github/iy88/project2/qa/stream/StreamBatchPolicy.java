package io.github.iy88.project2.qa.stream;

/** Flush thresholds applied by the generator before fixing a batch number and payload hash. */
public record StreamBatchPolicy(int maxMillis, int maxBytes, int maxItems) {
    public StreamBatchPolicy {
        if (maxMillis < 1 || maxBytes < 1 || maxItems < 1) {
            throw new IllegalArgumentException("batch thresholds must be positive");
        }
    }

    public boolean shouldFlush(long elapsedMillis, int pendingBytes, int pendingItems) {
        return elapsedMillis >= maxMillis || pendingBytes >= maxBytes || pendingItems >= maxItems;
    }
}
