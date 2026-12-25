package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;

/**
 * Consumes accepted generation tasks by transactionally persisting and dispatching one model
 * stage task, then releasing immediately. Model calls run on their own stage queues; deadline
 * and timeout handling stay here and never revive terminal work.
 */
public final class GenerationWorker {
    public enum ProcessingOutcome {
        PROCESSED,
        RETRY_SCHEDULED,
        TIMED_OUT,
        NOT_DUE,
        SKIPPED,
        STALE
    }

    private static final List<GenerationState> ACTIVE_STATES =
            List.of(GenerationState.QUEUED, GenerationState.RUNNING);

    private final TransactionRunner transactions;
    private final QaGenerationRepository generations;
    private final QaGenerationModelStageRepository modelStages;
    private final GenerationOutbox outbox;
    private final QaPorts.QaMutationPort mutations;
    private final GenerationStreamPort stream;
    private final Clock clock;
    private final Duration executionWindow;
    private final int maxAttempts;

    public GenerationWorker(TransactionRunner transactions, QaGenerationRepository generations,
            QaGenerationContextRepository contexts, QaGenerationModelStageRepository modelStages,
            GenerationOutbox outbox, QaPorts.QaMutationPort mutations, GenerationStreamPort stream,
            Clock clock, Duration executionWindow, Duration retryDelay, int maxAttempts) {
        this.transactions = Objects.requireNonNull(transactions);
        this.generations = Objects.requireNonNull(generations);
        Objects.requireNonNull(contexts);
        this.modelStages = Objects.requireNonNull(modelStages);
        this.outbox = Objects.requireNonNull(outbox);
        this.mutations = Objects.requireNonNull(mutations);
        this.stream = Objects.requireNonNull(stream);
        this.clock = Objects.requireNonNull(clock);
        if (executionWindow == null || executionWindow.isZero() || executionWindow.isNegative()) {
            throw new IllegalArgumentException("executionWindow must be positive");
        }
        if (retryDelay == null || retryDelay.isNegative()) {
            throw new IllegalArgumentException("retryDelay must not be negative");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }
        this.executionWindow = executionWindow;
        this.maxAttempts = maxAttempts;
    }

    public ProcessingOutcome processTask(GenerationPayloads.GenerationTask task) {
        Objects.requireNonNull(task, "task");
        return GenerationTerminalTransaction.run(transactions, attempt -> claimAndDispatch(task, attempt));
    }

    private ProcessingOutcome claimAndDispatch(GenerationPayloads.GenerationTask task,
            GenerationTerminalTransaction attempt) {
        QaGenerationEntity probe = generations.findById(task.generationId()).orElse(null);
        if (probe == null) {
            return ProcessingOutcome.SKIPPED;
        }
        QaPorts.LockedQa locked = mutations.lockForGeneration(probe.sessionId(), probe.id(),
                probe.answerVersionId());
        if (locked == null) {
            return ProcessingOutcome.STALE;
        }
        QaGenerationEntity generation = generations.findLocked(probe.id(), probe.sessionId()).orElse(null);
        if (generation == null || generation.terminal()) {
            return ProcessingOutcome.SKIPPED;
        }
        if (generation.stageRevision() != task.stageRevision()
                || generation.dispatchNo() != task.dispatchNo()
                || !task.options().equals(generation.generationOptions().frozen())) {
            return ProcessingOutcome.STALE;
        }
        if (!dispatchableStage(generation)) {
            return ProcessingOutcome.STALE;
        }
        Instant now = clock.instant();
        if (!now.isBefore(generation.generationDeadline())) {
            failTimeoutInTx(generation, now, attempt);
            return ProcessingOutcome.TIMED_OUT;
        }
        Instant executionDeadline = now.plus(executionWindow);
        if (executionDeadline.isAfter(generation.generationDeadline())) {
            executionDeadline = generation.generationDeadline();
        }
        if (!generation.startExecution(task.stageRevision(), task.dispatchNo(), now, executionDeadline)) {
            return ProcessingOutcome.STALE;
        }
        GenerationStage nextStage = nextStage(generation);
        String route = routeFor(nextStage);
        UUID stageTaskId = UUID.randomUUID();
        UUID stageItemId = UUID.randomUUID();
        if (!generation.advanceStage(nextStage, stageTaskId,
                generation.stageRevision(), generation.activeModelTaskId())) {
            return ProcessingOutcome.STALE;
        }
        QaGenerationModelStageEntity stage = QaGenerationModelStageEntity.queued(stageTaskId, stageItemId,
                generation.id(), generation.stageRevision(), nextStage, route,
                generation.executionEpoch(), now);
        modelStages.saveAndFlush(stage);
        outbox.dispatchModelInTx(route,
                new GenerationPayloads.ModelTask(stageTaskId, stageItemId, stage.dispatchNo(),
                        taskOptions(generation)), now);
        return ProcessingOutcome.PROCESSED;
    }

    private boolean dispatchableStage(QaGenerationEntity generation) {
        GenerationStage stage = generation.stage();
        if (stage == GenerationStage.ACCEPTED || stage == GenerationStage.PLAN) {
            return true;
        }
        return generation.state() == GenerationState.QUEUED && generation.dispatchNo() > 1
                && generation.dispatchNo() <= maxAttempts
                && (stage == GenerationStage.QUERY_EMBEDDING || stage == GenerationStage.RERANK
                        || stage == GenerationStage.GENERATE);
    }

    private GenerationStage nextStage(QaGenerationEntity generation) {
        GenerationStage stage = generation.stage();
        if (stage != GenerationStage.ACCEPTED && stage != GenerationStage.PLAN) {
            return stage;
        }
        return generation.generationOptions().effective().queryRewriteEnabled()
                ? GenerationStage.PLAN : GenerationStage.QUERY_EMBEDDING;
    }

    private static String routeFor(GenerationStage stage) {
        return switch (stage) {
            case PLAN -> QaGenerationTopology.MODEL_GENERATE;
            case QUERY_EMBEDDING -> QaGenerationTopology.MODEL_QUERY_EMBEDDING;
            case RERANK -> QaGenerationTopology.MODEL_RERANK;
            case GENERATE -> QaGenerationTopology.MODEL_GENERATE;
            default -> throw new IllegalArgumentException("unsupported model stage " + stage);
        };
    }

    private static io.github.iy88.project2.qa.QaGenerationOptions.Frozen taskOptions(
            QaGenerationEntity generation) {
        return generation.generationOptions().frozen();
    }

    public ProcessingOutcome processDeadline(GenerationPayloads.Deadline deadline) {
        Objects.requireNonNull(deadline, "deadline");
        // Resolve immutable lock coordinates outside the mutation transaction. A managed probe
        // would mask progress committed by a stream writer while waiting for the session lock.
        QaGenerationEntity probe = generations.findById(deadline.generationId()).orElse(null);
        if (probe == null) {
            return ProcessingOutcome.SKIPPED;
        }
        return GenerationTerminalTransaction.run(transactions, attempt -> {
            QaPorts.LockedQa locked = mutations.lockForGeneration(probe.sessionId(), probe.id(),
                    probe.answerVersionId());
            QaGenerationEntity generation = generations.findLocked(probe.id(), probe.sessionId()).orElse(null);
            if (locked == null || generation == null || generation.terminal()) {
                return ProcessingOutcome.SKIPPED;
            }
            if (generation.scheduledDeadline().toEpochMilli() != deadline.deadlineEpochMs()) {
                return ProcessingOutcome.STALE;
            }
            Instant now = clock.instant();
            if (now.isBefore(generation.scheduledDeadline())) {
                return ProcessingOutcome.NOT_DUE;
            }
            if (now.isBefore(generation.generationDeadline())) {
                if (generation.generationDeadline().toEpochMilli() == deadline.deadlineEpochMs()) {
                    return ProcessingOutcome.NOT_DUE;
                }
                generation.rescheduleDeadline();
                outbox.scheduleDeadlineInTx(generation.id(), generation.generationDeadline());
                return ProcessingOutcome.PROCESSED;
            }
            failTimeoutInTx(generation, now, attempt);
            return ProcessingOutcome.TIMED_OUT;
        });
    }

    public int scanTimeouts(int limit) {
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("timeout scan limit must be between 1 and 1000");
        }
        Instant now = clock.instant();
        List<QaGenerationEntity> overdue = generations.findOverdue(ACTIVE_STATES, now,
                PageRequest.of(0, limit));
        int handled = 0;
        for (QaGenerationEntity candidate : overdue) {
            QaGenerationEntity probe = generations.findById(candidate.id()).orElse(null);
            if (probe == null) {
                continue;
            }
            Boolean changed = GenerationTerminalTransaction.run(transactions,
                    attempt -> expireOne(probe, now, attempt));
            if (Boolean.TRUE.equals(changed)) {
                handled++;
            }
        }
        return handled;
    }

    private boolean expireOne(QaGenerationEntity probe, Instant now, GenerationTerminalTransaction attempt) {
        QaPorts.LockedQa locked = mutations.lockForGeneration(probe.sessionId(), probe.id(),
                probe.answerVersionId());
        QaGenerationEntity generation = generations.findLocked(probe.id(), probe.sessionId()).orElse(null);
        if (locked == null || generation == null || generation.terminal()
                || now.isBefore(generation.generationDeadline())) {
            return false;
        }
        failTimeoutInTx(generation, now, attempt);
        return true;
    }

    private void failTimeoutInTx(QaGenerationEntity generation, Instant now, GenerationTerminalTransaction attempt) {
        Optional<GenerationStreamPort.CommittedTerminal> committed =
                stream.committedTerminalInTx(generation.id(), generation.answerVersionId());
        if (committed.isPresent()) {
            GenerationStreamPort.CommittedTerminal terminal = committed.get();
            GenerationState state = GenerationState.valueOf(terminal.terminalState());
            mutations.completeInTx(generation.id(), generation.answerVersionId(), state.name(),
                    terminal.failureCode(), terminal.endedAt());
            if (!generation.complete(state, terminal.endedAt(), generation.stageRevision(),
                    generation.executionEpoch())) {
                throw new IllegalStateException("generation terminal CAS failed after timeout receipt");
            }
            modelStages.clearResultPayloads(generation.id(), now);
            return;
        }
        if (attempt.failed()) {
            GenerationTerminalFinalizer.completeInTx(generation, GenerationState.FAILED,
                    GenerationTerminalTransaction.RECORD_FAILED, now, stream, mutations);
            modelStages.clearResultPayloads(generation.id(), now);
            return;
        }
        attempt.beginSuccess();
        if (stream.canCompleteFromReceiptInTx(generation.id(), generation.answerVersionId())) {
            GenerationTerminalFinalizer.completeInTx(generation, GenerationState.COMPLETED, null, now,
                    stream, mutations);
        } else {
            GenerationTerminalFinalizer.completeInTx(generation, GenerationState.FAILED,
                    GenerationTerminalFinalizer.TIMEOUT_CODE, now, stream, mutations);
        }
        modelStages.clearResultPayloads(generation.id(), now);
    }
}
