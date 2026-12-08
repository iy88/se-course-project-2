package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.core.async.message.MessageIntent;

@FunctionalInterface
public interface AccountIdentityOutbox {
    void enqueue(MessageIntent intent);
}
