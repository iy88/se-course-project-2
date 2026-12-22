package io.github.iy88.project2.qa.generation;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Embeddable
public class GenerationContextKey implements Serializable {
    @Column(name = "generation_id")
    private UUID generationId;

    @Column(name = "ordinal")
    private int ordinal;

    protected GenerationContextKey() {
    }

    public GenerationContextKey(UUID generationId, int ordinal) {
        this.generationId = Objects.requireNonNull(generationId, "generationId");
        if (ordinal < 0) {
            throw new IllegalArgumentException("ordinal must not be negative");
        }
        this.ordinal = ordinal;
    }

    public UUID generationId() {
        return generationId;
    }

    public int ordinal() {
        return ordinal;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GenerationContextKey key
                && Objects.equals(generationId, key.generationId) && ordinal == key.ordinal;
    }

    @Override
    public int hashCode() {
        return Objects.hash(generationId, ordinal);
    }
}
