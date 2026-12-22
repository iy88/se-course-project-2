package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationStage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

record QaStageClaim(UUID taskId, UUID itemId, UUID generationId, UUID sessionId, UUID actorId,
        AccessLevel accessLevel, UUID questionVersionId, UUID answerVersionId, UUID requestId,
        List<QaPorts.MessageRef> orderedContext, GenerationStage stage, long stageRevision,
        int generationDispatchNo, int executionEpoch, UUID streamAttemptId,
        long streamProducerExecutionEpoch, long committedBatchNo, Instant acceptedAt,
        Instant generationDeadline, Instant executionDeadline,
        QaGenerationOptions.Resolved generationOptions) {
    QaStageClaim {
    }
}
