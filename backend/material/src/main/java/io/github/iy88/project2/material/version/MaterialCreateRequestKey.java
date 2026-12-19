package io.github.iy88.project2.material.version;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/** Composite key of the material creation idempotency record. */
public class MaterialCreateRequestKey implements Serializable {
    private UUID issuerId;
    private UUID requestId;

    public MaterialCreateRequestKey() { }

    public MaterialCreateRequestKey(UUID issuerId, UUID requestId) {
        this.issuerId = issuerId;
        this.requestId = requestId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof MaterialCreateRequestKey key)) {
            return false;
        }
        return Objects.equals(issuerId, key.issuerId) && Objects.equals(requestId, key.requestId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(issuerId, requestId);
    }
}
