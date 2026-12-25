package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.GenerationTerminalFinalizer;
import io.github.iy88.project2.qa.generation.GenerationTerminalTransaction;
import io.github.iy88.project2.qa.generation.QaGenerationContextEntity;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Persists model-stage claims, outcomes and completion receipts in PostgreSQL transactions. */
final class QaStagePersistence {
    private final TransactionRunner transactions;
    private final QaGenerationRepository generations;
    private final QaGenerationContextRepository contexts;
    private final QaGenerationModelStageRepository stageStore;
    private final QaPorts.QaMutationPort mutations;
    private final GenerationStreamPort stream;
    private final GenerationOutbox outbox;
    private final Clock clock;
    private final int maxAttempts;
    private final Duration retryDelay;

    QaStagePersistence(TransactionRunner transactions, QaGenerationRepository generations,
            QaGenerationContextRepository contexts, QaGenerationModelStageRepository stageStore,
            QaPorts.QaMutationPort mutations, GenerationStreamPort stream, GenerationOutbox outbox,
            Clock clock, int maxAttempts, Duration retryDelay) {
        this.transactions = Objects.requireNonNull(transactions);
        this.generations = Objects.requireNonNull(generations);
        this.contexts = Objects.requireNonNull(contexts);
        this.stageStore = Objects.requireNonNull(stageStore);
        this.mutations = Objects.requireNonNull(mutations);
        this.stream = Objects.requireNonNull(stream);
        this.outbox = Objects.requireNonNull(outbox);
        this.clock = Objects.requireNonNull(clock);
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }
        if (retryDelay == null || retryDelay.isNegative()) {
            throw new IllegalArgumentException("retryDelay must not be negative");
        }
        this.maxAttempts = maxAttempts;
        this.retryDelay = retryDelay;
    }

    QaStageClaim begin(String route, GenerationPayloads.ModelTask task) {
        return transactions.inTransaction(() -> beginInTx(route, task));
    }

    private QaStageClaim beginInTx(String route, GenerationPayloads.ModelTask task) {
        QaGenerationModelStageEntity probe = stageStore.findById(task.taskId()).orElse(null);
        if (probe == null) {
            return null;
        }
        QaGenerationEntity generationProbe = generations.findById(probe.generationId()).orElse(null);
        if (generationProbe == null) {
            return null;
        }
        QaPorts.LockedQa locked = mutations.lockForGeneration(generationProbe.sessionId(),
                generationProbe.id(), generationProbe.answerVersionId());
        if (locked == null) {
            return null;
        }
        QaGenerationEntity generation = generations.findLocked(generationProbe.id(),
                generationProbe.sessionId()).orElse(null);
        QaGenerationModelStageEntity stage = stageStore.findLockedByTaskId(task.taskId()).orElse(null);
        if (generation == null || stage == null || !QaStageSupport.generationMatches(generation, stage)) {
            return null;
        }
        if (!stage.route().equals(route) || !stage.itemId().equals(task.itemId())
                || stage.dispatchNo() != task.dispatchNo()
                || !task.options().equals(generation.generationOptions().frozen())) {
            return null;
        }
        Instant now = clock.instant();
        if (!now.isBefore(QaStageSupport.deadline(generation))) {
            return null;
        }
        if (!stage.beginRun(task.dispatchNo(), now)) {
            return null;
        }
        generation.progress(now);
        stageStore.saveAndFlush(stage);
        List<QaPorts.MessageRef> ordered = orderedContext(generation.id());
        return new QaStageClaim(stage.taskId(), stage.itemId(), generation.id(), generation.sessionId(),
                generation.actorId(), generation.accessLevel(), generation.questionVersionId(),
                generation.answerVersionId(), generation.requestId(), ordered, stage.stage(),
                stage.stageRevision(), generation.dispatchNo(), stage.executionEpoch(),
                generation.streamAttemptId(), generation.streamProducerExecutionEpoch() == null
                        ? 0L : generation.streamProducerExecutionEpoch(), generation.committedBatchNo(),
                generation.acceptedAt(), generation.generationDeadline(), generation.executionDeadline(),
                generation.generationOptions());
    }

    private List<QaPorts.MessageRef> orderedContext(UUID generationId) {
        List<QaPorts.MessageRef> ordered = new ArrayList<>();
        for (QaGenerationContextEntity row :
                contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId)) {
            if (row.questionVersionId() != null) {
                ordered.add(QaPorts.MessageRef.user(row.questionVersionId()));
            } else {
                ordered.add(QaPorts.MessageRef.assistant(row.answerVersionId()));
            }
        }
        return List.copyOf(ordered);
    }

    void finish(QaStageClaim claim, QaStageOutcome outcome) {
        transactions.inTransaction(() -> {
            finishInTx(claim, outcome);
            return null;
        });
    }

    private void finishInTx(QaStageClaim claim, QaStageOutcome outcome) {
        QaGenerationEntity probe = generations.findById(claim.generationId()).orElse(null);
        if (probe == null) {
            return;
        }
        QaPorts.LockedQa locked = mutations.lockForGeneration(probe.sessionId(), probe.id(),
                probe.answerVersionId());
        if (locked == null) {
            return;
        }
        QaGenerationEntity generation = generations.findLocked(probe.id(), probe.sessionId()).orElse(null);
        QaGenerationModelStageEntity stage = stageStore.findLockedByTaskId(claim.taskId()).orElse(null);
        if (generation == null || stage == null || !QaStageSupport.generationMatches(generation, stage)
                || stage.taskState() != TaskState.RUNNING || !claim.stage().equals(stage.stage())) {
            return;
        }
        Instant now = clock.instant();
        if (outcome.state() == TaskState.SUCCEEDED) {
            if (!stage.succeed(outcome.fingerprint(), outcome.resultRef(), outcome.payload(), now)) {
                throw new IllegalStateException("stage success CAS failed");
            }
            stageStore.saveAndFlush(stage);
            outbox.completeModelInTx(new GenerationPayloads.ModelCompleted(stage.taskId(),
                    generation.id(), stage.taskState().name(), stage.resultRef()), now);
            return;
        }
        if (!stage.fail(outcome.failureCode(), now)) {
            throw new IllegalStateException("stage failure CAS failed");
        }
        if (scheduleRetryInTx(generation, outcome, now)) {
            stageStore.saveAndFlush(stage);
            return;
        }
        stageStore.saveAndFlush(stage);
        outbox.completeModelInTx(new GenerationPayloads.ModelCompleted(stage.taskId(),
                generation.id(), stage.taskState().name(), stage.resultRef()), now);
    }

    private boolean scheduleRetryInTx(QaGenerationEntity generation, QaStageOutcome outcome,
            Instant now) {
        if (!outcome.retryable() || generation.hasStreamCommit()
                || !now.isBefore(generation.generationDeadline())
                || generation.dispatchNo() >= maxAttempts) {
            return false;
        }
        Instant availableAt = retryAvailableAt(generation, outcome, now);
        if (!availableAt.isBefore(generation.generationDeadline())
                || !generation.planRetry(generation.dispatchNo(), generation.executionEpoch(), availableAt)) {
            return false;
        }
        outbox.dispatchGenerationInTx(generation.id(), generation.stageRevision(),
                generation.dispatchNo(), availableAt, generation.generationOptions().frozen());
        return true;
    }

    private Instant retryAvailableAt(QaGenerationEntity generation, QaStageOutcome outcome,
            Instant now) {
        Instant requested = outcome.retryAt();
        if (requested != null && requested.isAfter(now)) {
            return requested;
        }
        return now.plus(retryBackoff(retryDelay, generation.dispatchNo(), generation.id()));
    }

    /** Local exponential backoff with deterministic jitter, bounded by the generation deadline. */
    static Duration retryBackoff(Duration base, int attempt, java.util.UUID generationId) {
        if (base == null || base.isNegative() || base.isZero()) {
            throw new IllegalArgumentException("retryDelay must be positive");
        }
        int exponent = Math.min(Math.max(0, attempt - 1), 30);
        long baseMillis;
        long delayMillis;
        try {
            baseMillis = base.toMillis();
            delayMillis = Math.multiplyExact(baseMillis, 1L << exponent);
        } catch (ArithmeticException overflow) {
            delayMillis = Long.MAX_VALUE / 4;
        }
        if (attempt > 1) {
            int jitterPercent = Math.floorMod(java.util.Objects.hash(generationId, attempt), 26);
            long jitter = delayMillis / 100 * jitterPercent;
            delayMillis = delayMillis > Long.MAX_VALUE - jitter ? Long.MAX_VALUE / 4 : delayMillis + jitter;
        }
        return Duration.ofMillis(delayMillis).truncatedTo(ChronoUnit.MILLIS);
    }

    void applyCompletion(GenerationPayloads.ModelCompleted completed) {
        GenerationTerminalTransaction.run(transactions, attempt -> {
            applyCompletionInTx(completed, attempt);
            return null;
        });
    }

    private void applyCompletionInTx(GenerationPayloads.ModelCompleted completed,
            GenerationTerminalTransaction attempt) {
        QaGenerationModelStageEntity probe = stageStore.findById(completed.taskId()).orElse(null);
        if (probe == null || !probe.generationId().equals(completed.businessRef())) {
            return;
        }
        QaGenerationEntity generationProbe = generations.findById(probe.generationId()).orElse(null);
        if (generationProbe == null) {
            return;
        }
        QaPorts.LockedQa locked = mutations.lockForGeneration(generationProbe.sessionId(),
                generationProbe.id(), generationProbe.answerVersionId());
        if (locked == null) {
            return;
        }
        QaGenerationEntity generation = generations.findLocked(generationProbe.id(),
                generationProbe.sessionId()).orElse(null);
        QaGenerationModelStageEntity stage = stageStore.findLockedByTaskId(completed.taskId()).orElse(null);
        if (!completionMatches(generation, stage, completed)) {
            return;
        }
        if (attempt.failed()) {
            completeTerminal(generation, stage, GenerationState.FAILED,
                    GenerationTerminalTransaction.RECORD_FAILED, clock.instant());
        } else {
            applyLockedCompletion(generation, stage, clock.instant(), attempt);
        }
    }

    private static boolean completionMatches(QaGenerationEntity generation,
            QaGenerationModelStageEntity stage, GenerationPayloads.ModelCompleted completed) {
        if (generation == null || stage == null || stage.completionAppliedAt() != null) {
            return false;
        }
        if (!QaStageSupport.generationMatches(generation, stage) || generation.terminal()
                || generation.state() != GenerationState.RUNNING) {
            return false;
        }
        TaskState reported = parseTaskState(completed.state());
        return (reported == TaskState.SUCCEEDED || reported == TaskState.FAILED)
                && stage.taskState() == reported
                && Objects.equals(stage.resultRef(), completed.resultRef());
    }

    private static TaskState parseTaskState(String state) {
        try {
            return TaskState.valueOf(state);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private void applyLockedCompletion(QaGenerationEntity generation, QaGenerationModelStageEntity stage,
            Instant now, GenerationTerminalTransaction attempt) {
        if (stage.taskState() == TaskState.FAILED) {
            String code = stage.failureCode() == null ? QaModelStageWorker.GENERATION_FAILED
                    : stage.failureCode();
            completeTerminal(generation, stage, GenerationState.FAILED, code, now);
            return;
        }
        if (!now.isBefore(generation.generationDeadline())) {
            attempt.beginSuccess();
            if (stream.canCompleteFromReceiptInTx(generation.id(), generation.answerVersionId())) {
                completeTerminal(generation, stage, GenerationState.COMPLETED, null, now);
            } else {
                completeTerminal(generation, stage, GenerationState.FAILED,
                        GenerationTerminalFinalizer.TIMEOUT_CODE, now);
            }
            return;
        }
        if (stage.stage() == GenerationStage.GENERATE) {
            attempt.beginSuccess();
            completeTerminal(generation, stage, GenerationState.COMPLETED, null, now);
            return;
        }
        advanceStage(generation, stage, now);
    }

    private void completeTerminal(QaGenerationEntity generation, QaGenerationModelStageEntity stage,
            GenerationState state, String code, Instant now) {
        GenerationTerminalFinalizer.completeInTx(generation, state, code, now, stream, mutations);
        if (!stage.markCompletionApplied(now)) {
            throw new IllegalStateException("Generation completion was already applied");
        }
        stageStore.saveAndFlush(stage);
        stageStore.clearResultPayloads(generation.id(), now);
    }

    private void advanceStage(QaGenerationEntity generation, QaGenerationModelStageEntity stage,
            Instant now) {
        GenerationStage nextStage = switch (stage.stage()) {
            case PLAN -> GenerationStage.QUERY_EMBEDDING;
            case QUERY_EMBEDDING -> GenerationStage.RERANK;
            default -> GenerationStage.GENERATE;
        };
        String nextRoute = switch (nextStage) {
            case QUERY_EMBEDDING -> QaGenerationTopology.MODEL_QUERY_EMBEDDING;
            case RERANK -> QaGenerationTopology.MODEL_RERANK;
            default -> QaGenerationTopology.MODEL_GENERATE;
        };
        UUID nextTaskId = UUID.randomUUID();
        UUID nextItemId = UUID.randomUUID();
        if (!generation.advanceStage(nextStage, nextTaskId, stage.stageRevision(), stage.taskId())) {
            return;
        }
        if (!stage.markCompletionApplied(now)) {
            throw new IllegalStateException("completion deduplication failed");
        }
        QaGenerationModelStageEntity next = QaGenerationModelStageEntity.queued(nextTaskId, nextItemId,
                generation.id(), generation.stageRevision(), nextStage, nextRoute,
                generation.executionEpoch(), now);
        stageStore.saveAndFlush(stage);
        stageStore.saveAndFlush(next);
        outbox.dispatchModelInTx(nextRoute,
                new GenerationPayloads.ModelTask(nextTaskId, nextItemId, next.dispatchNo(),
                        taskOptions(generation)), now);
    }

    private static io.github.iy88.project2.qa.QaGenerationOptions.Frozen taskOptions(
            QaGenerationEntity generation) {
        return generation.generationOptions().frozen();
    }
}
