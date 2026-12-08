package io.github.iy88.project2.core.async.outbox;

public enum PublishOutcome {
    CONFIRMED,
    UNROUTABLE,
    REJECTED,
    UNKNOWN
}
