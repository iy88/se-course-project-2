package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.stream.GenerationStreamCallback;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Generation-owned lock and watermark callbacks used by the stream slice. JpaStreamWriter has
 * already acquired the session lock through QaMutationPort before entering these methods.
 */
public final class QaGenerationStreamCallback implements GenerationStreamCallback {
    private final GenerationCompletionReceipt.Reader receipts;
    private final QaGenerationRepository generations;
    private final Clock clock;

    public QaGenerationStreamCallback(QaGenerationRepository generations, GenerationCompletionReceipt.Reader receipts) {
        this(generations, receipts, Clock.systemUTC());
    }

    QaGenerationStreamCallback(QaGenerationRepository generations, GenerationCompletionReceipt.Reader receipts,
            Clock clock) {
        this.clock = Objects.requireNonNull(clock);
        this.receipts = Objects.requireNonNull(receipts);
        this.generations = Objects.requireNonNull(generations);
    }

    @Override
    public GenerationStreamLock lockStreamStateInTx(UUID sessionId, UUID generationId,
            UUID answerVersionId) {
        QaGenerationEntity generation = generations.findLockedById(generationId)
                .orElseThrow(() -> stale("generation does not exist"));
        if (!generation.sessionId().equals(sessionId)
                || !generation.answerVersionId().equals(answerVersionId)) {
            throw stale("generation lock identity does not match");
        }
        return lock(generation);
    }

    @Override
    public void updateCommittedBatchInTx(UUID generationId, UUID attemptId,
            long producerExecutionEpoch, long batchNo) {
        QaGenerationEntity generation = generations.findLockedById(generationId)
                .orElseThrow(() -> stale("generation does not exist"));
        Optional<GenerationCompletionReceipt> sealed = receipts.findLatestCompletionReceipt(generationId);
        if (sealed != null && sealed.isPresent()) {
            throw stale("stream attempt is sealed by a completion receipt");
        }
        long previous = generation.committedBatchNo();
        if (producerExecutionEpoch < 1 || producerExecutionEpoch > Integer.MAX_VALUE
                || !generation.recordCommittedBatch(attemptId, (int) producerExecutionEpoch, batchNo)) {
            throw stale("stream batch does not match the active generation attempt");
        }
        if (batchNo > previous) {
            generation.progress(clock.instant());
        }
    }

    @Override
    public boolean verifyFinalCredentialInTx(StreamTerminalCredential credential) {
        Objects.requireNonNull(credential, "credential");
        QaGenerationEntity generation = generations.findLockedById(credential.generationId()).orElse(null);
        if (!matchesGeneration(generation, credential)) {
            return false;
        }
        Optional<GenerationCompletionReceipt> found = findCompletionReceipt(credential);
        if (found == null || found.isEmpty()) {
            return false;
        }
        return matchesReceipt(found.get(), credential);
    }

    private static boolean matchesGeneration(QaGenerationEntity generation, StreamTerminalCredential credential) {
        if (generation == null || generation.state() != GenerationState.RUNNING) {
            return false;
        }
        return generation.answerVersionId().equals(credential.answerVersionId())
                && activeTaskMatches(generation.activeModelTaskId(), credential.taskId())
                && attemptMatches(generation.streamAttemptId(), credential.attemptId())
                && epochMatches(generation.streamProducerExecutionEpoch(),
                        credential.producerExecutionEpoch())
                && generation.committedBatchNo() == credential.finalBatchNo();
    }

    private static boolean activeTaskMatches(UUID activeTaskId, UUID taskId) {
        return activeTaskId == null || activeTaskId.equals(taskId);
    }

    private static boolean attemptMatches(UUID attemptId, UUID credentialAttemptId) {
        return attemptId != null && attemptId.equals(credentialAttemptId);
    }

    private static boolean epochMatches(Integer epoch, long credentialEpoch) {
        return epoch != null && epoch == credentialEpoch;
    }

    private Optional<GenerationCompletionReceipt> findCompletionReceipt(StreamTerminalCredential credential) {
        Optional<GenerationCompletionReceipt> found = receipts
                .findCompletionReceiptByTaskId(credential.taskId());
        if (found == null || found.isEmpty()) {
            found = receipts.findLatestCompletionReceipt(credential.generationId());
        }
        return found;
    }

    private static boolean matchesReceipt(GenerationCompletionReceipt receipt,
            StreamTerminalCredential credential) {
        return receipt.generationId().equals(credential.generationId())
                && receipt.taskId().equals(credential.taskId())
                && receipt.attemptId().equals(credential.attemptId())
                && receipt.producerExecutionEpoch() == credential.producerExecutionEpoch()
                && receipt.finalBatchNo() == credential.finalBatchNo();
    }

    @Override
    public void markTerminalInTx(UUID generationId, UUID answerVersionId, String terminalState,
            String failureCode, Instant endedAt) {
        QaGenerationEntity generation = generations.findLockedById(generationId)
                .orElseThrow(() -> stale("generation does not exist"));
        if (!generation.answerVersionId().equals(answerVersionId)
                || endedAt == null || !generation.markTerminalFromStream(terminalState, failureCode, endedAt)) {
            throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                    "generation terminal state conflicts with the stream terminal");
        }
    }

    private static GenerationStreamLock lock(QaGenerationEntity generation) {
        return new GenerationStreamLock(generation.id(), generation.sessionId(),
                generation.answerVersionId(), generation.state().name(), generation.streamAttemptId(),
                generation.streamProducerExecutionEpoch() == null
                        ? 0L : generation.streamProducerExecutionEpoch(),
                generation.committedBatchNo(), generation.generationDeadline());
    }

    private static StreamException stale(String message) {
        return new StreamException(StreamException.Code.STALE_GENERATION, message);
    }
}
