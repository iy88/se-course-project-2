package io.github.iy88.project2.core.async.runtime;

/** Local worker hint. Each listener rechecks durable state and owns its transaction. */
public record RecoveryRequested() {
}
