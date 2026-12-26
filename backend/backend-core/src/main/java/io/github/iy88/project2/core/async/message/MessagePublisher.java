package io.github.iy88.project2.core.async.message;

import io.github.iy88.project2.core.async.outbox.PublishOutcome;

import java.util.ArrayList;
import java.util.List;

public interface MessagePublisher {

    record Publication(MessageEnvelope envelope, byte[] body) { }

    /** Keep result order aligned with input. The caller holds the takeover barrier until return. */
    default List<PublishOutcome> publishBatch(List<Publication> batch, Runnable beforeSend)
            throws InterruptedException {
        List<PublishOutcome> outcomes = new ArrayList<>(batch.size());
        for (Publication item : batch) {
            beforeSend.run();
            outcomes.add(publish(item.envelope(), item.body()));
        }
        return outcomes;
    }

    PublishOutcome publish(MessageEnvelope envelope, byte[] encodedEnvelope) throws InterruptedException;
}
