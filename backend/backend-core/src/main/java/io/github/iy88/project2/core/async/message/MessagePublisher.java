package io.github.iy88.project2.core.async.message;

import io.github.iy88.project2.core.async.outbox.PublishOutcome;

public interface MessagePublisher {

    PublishOutcome publish(MessageEnvelope envelope, byte[] encodedEnvelope) throws InterruptedException;
}
