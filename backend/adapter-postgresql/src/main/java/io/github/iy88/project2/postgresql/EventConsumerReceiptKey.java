package io.github.iy88.project2.postgresql;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public class EventConsumerReceiptKey implements Serializable {
    @Column(name = "event_or_task_id")
    private UUID eventOrTaskId;

    @Column(name = "consumer_name")
    private String consumerName;

    @Column(name = "scope_key")
    private String scopeKey;

    protected EventConsumerReceiptKey() {
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof EventConsumerReceiptKey key)) {
            return false;
        }
        return Objects.equals(eventOrTaskId, key.eventOrTaskId)
                && Objects.equals(consumerName, key.consumerName) && Objects.equals(scopeKey, key.scopeKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(eventOrTaskId, consumerName, scopeKey);
    }
}
