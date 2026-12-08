package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.core.async.message.MessageIntent;

/**
 * Future subscriber boundary for identity change delivery. A subscriber registers the port and
 * the corresponding queue before identity facts are turned into outbox intents.
 */
@FunctionalInterface
public interface AccountIdentityOutbox {
    void enqueue(MessageIntent intent);
}
