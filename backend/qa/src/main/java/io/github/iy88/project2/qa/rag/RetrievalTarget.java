package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;

/** Embedding/index binding required before historical query vectors may be reused. */
public record RetrievalTarget(String model, int dimensions, String indexGeneration) {
    public RetrievalTarget {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("A retrieval target requires its model");
        }
        if (dimensions < 1) {
            throw new IllegalArgumentException("A retrieval target requires positive dimensions");
        }
        if (indexGeneration == null || indexGeneration.isBlank()) {
            throw new IllegalArgumentException("A retrieval target requires its index generation");
        }
    }

    public static RetrievalTarget from(EvidenceSearchPort.EmbeddingTarget target) {
        return target == null ? null
                : new RetrievalTarget(target.model(), target.dimensions(), target.indexGeneration());
    }
}
