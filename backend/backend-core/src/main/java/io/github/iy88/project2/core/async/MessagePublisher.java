package io.github.iy88.project2.core.async;

public interface MessagePublisher {

    PublishOutcome publish(MessageEnvelope envelope, byte[] encodedEnvelope) throws InterruptedException;
}
