package io.github.iy88.project2.qa.stream;

import java.util.UUID;

/** One evidence version from the actual model input basis of an answer. */
public record QaBasisEntry(UUID materialId, UUID materialVersionId) {
    public QaBasisEntry {
        if (materialId == null) {
            throw new IllegalArgumentException("materialId is required");
        }
        if (materialVersionId == null) {
            throw new IllegalArgumentException("materialVersionId is required");
        }
    }
}
