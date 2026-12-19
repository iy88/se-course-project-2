package io.github.iy88.project2.qa.bridge;

import java.util.UUID;

/** Query-vector seam used by the bridge so the model-attempt implementation stays in search. */
@FunctionalInterface
public interface QaQueryEmbedding {
    float[] embed(String text, UUID actorId, UUID answerVersionId);
}
