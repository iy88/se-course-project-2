package io.github.iy88.project2.qa.rag;

import java.util.Objects;

/** One same-branch historical query vector bound to the embedding/index target that produced it. */
public record HistoryVector(String queryText, float[] vector, RetrievalTarget target) {
    public HistoryVector {
        if (queryText == null || queryText.isBlank()) {
            throw new IllegalArgumentException("A history vector requires its query text");
        }
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("A history vector requires a non-empty vector");
        }
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("A history vector must contain finite values");
            }
        }
        vector = vector.clone();
        target = Objects.requireNonNull(target, "target");
    }

    @Override
    public float[] vector() {
        return vector.clone();
    }
}
