package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable execution context handed to the RAG/model callback outside database transactions. */
public record GenerationWorkContext(
        UUID generationId,
        UUID sessionId,
        UUID actorId,
        AccessLevel accessLevel,
        UUID questionVersionId,
        UUID answerVersionId,
        UUID requestId,
        List<QaPorts.MessageRef> orderedContext,
        GenerationStage stage,
        long stageRevision,
        int dispatchNo,
        int executionEpoch,
        UUID streamAttemptId,
        long streamProducerExecutionEpoch,
        long committedBatchNo,
        Instant acceptedAt,
        Instant generationDeadline,
        Instant executionDeadline,
        QaGenerationOptions.Resolved generationOptions) {
    public GenerationWorkContext {
        Objects.requireNonNull(generationId, "generationId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(accessLevel, "accessLevel");
        Objects.requireNonNull(questionVersionId, "questionVersionId");
        Objects.requireNonNull(answerVersionId, "answerVersionId");
        Objects.requireNonNull(requestId, "requestId");
        orderedContext = List.copyOf(Objects.requireNonNull(orderedContext, "orderedContext"));
        Objects.requireNonNull(stage, "stage");
        occupiedStreamAttempt(streamAttemptId, streamProducerExecutionEpoch);
        Objects.requireNonNull(acceptedAt, "acceptedAt");
        Objects.requireNonNull(generationDeadline, "generationDeadline");
        Objects.requireNonNull(executionDeadline, "executionDeadline");
        generationOptions = generationOptions == null
                ? QaGenerationOptions.defaultResolved() : generationOptions;
    }

    public GenerationWorkContext(UUID generationId, UUID sessionId, UUID actorId,
            AccessLevel accessLevel, UUID questionVersionId, UUID answerVersionId, UUID requestId,
            List<QaPorts.MessageRef> orderedContext, GenerationStage stage, long stageRevision,
            int dispatchNo, int executionEpoch, UUID streamAttemptId, long streamProducerExecutionEpoch,
            long committedBatchNo, Instant acceptedAt, Instant generationDeadline,
            Instant executionDeadline) {
        this(generationId, sessionId, actorId, accessLevel, questionVersionId, answerVersionId,
                requestId, orderedContext, stage, stageRevision, dispatchNo, executionEpoch,
                streamAttemptId, streamProducerExecutionEpoch, committedBatchNo, acceptedAt,
                generationDeadline, executionDeadline, QaGenerationOptions.defaultResolved());
    }

    private static void occupiedStreamAttempt(UUID attemptId, long producerEpoch) {
        if (attemptId == null || producerEpoch < 1) {
            throw new IllegalArgumentException("a bound stream attempt is required for execution");
        }
    }
}
