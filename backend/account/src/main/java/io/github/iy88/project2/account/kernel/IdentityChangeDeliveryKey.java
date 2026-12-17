package io.github.iy88.project2.account.kernel;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public class IdentityChangeDeliveryKey implements Serializable {
    @Column(name = "change_id")
    private UUID changeId;

    @Column(name = "consumer")
    private String consumer;

    protected IdentityChangeDeliveryKey() {
    }

    public IdentityChangeDeliveryKey(UUID changeId, String consumer) {
        this.changeId = changeId;
        this.consumer = consumer;
    }

    public UUID changeId() {
        return changeId;
    }

    public String consumer() {
        return consumer;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof IdentityChangeDeliveryKey key)) {
            return false;
        }
        return Objects.equals(changeId, key.changeId) && Objects.equals(consumer, key.consumer);
    }

    @Override
    public int hashCode() {
        return Objects.hash(changeId, consumer);
    }
}
