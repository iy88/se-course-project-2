package io.github.iy88.project2.account;

import io.github.iy88.project2.core.async.MessageIntent;

@FunctionalInterface
public interface AccountIdentityOutbox {
    void enqueue(MessageIntent intent);
}
