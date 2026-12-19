package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;

/**
 * Executes accepted generations. Claiming and terminal writes run in short transactions that
 * always lock session before generation; the external GenerationWork callback runs outside any
 * transaction and late execution epochs are rejected by CAS checks.
 */
public final class GenerationWorker {
    public enum ProcessingOutcome {
        PROCESSED,
        RETRY_SCHEDULED,
        TIMED_OUT,
        SKIPPED,
        STALE
    }

    private static final List<GenerationState> ACTIVE_STATES =
            List.of(GenerationState.QUEUED, GenerationState.RUNNING);
    private static final String TIMEOUT_CODE = "QA_GENERATION_TIMEOUT";
    private static final String DEFAULT_FAILURE_CODE = "QA_GENERATION_FAILED";
    private static final String COMPLETION_CREDENTIAL_FAILURE = "QA_COMPLETION_CREDENTIAL_INVALID";

    private final TransactionRunner transactions;
    private final QaGenerationRepository generations;
    private final QaGenerationContextRepository contexts;
    private final GenerationOutbox outbox;
    private final QaPorts.QaMutationPort mutations;
    private final GenerationStreamPort stream;
    private final GenerationWork work;
    private final Clock clock;
    private final Duration executionWindow;
    private final Duration retryDelay;
    private final int maxAttempts;

    public GenerationWorker(TransactionRunner transactions, QaGenerationRepository generations,
            QaGenerationContextRepository contexts, GenerationOutbox outbox,
            QaPorts.QaMutationPort mutations, GenerationStreamPort stream, GenerationWork work,
            Clock clock, Duration executionWindow, Duration retryDelay, int maxAttempts) {
        this.transactions = Objects.requireNonNull(transactions);
        this.generations = Objects.requireNonNull(generations);
        this.contexts = Objects.requireNonNull(contexts);
        this.outbox = Objects.requireNonNull(outbox);
        this.mutations = Objects.requireNonNull(mutations);
        this.stream = Objects.requireNonNull(stream);
        this.work = Objects.requireNonNull(work);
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
        this.retryDelay = retryDelay;
        this.maxAttempts = maxAttempts;
    }

    public ProcessingOutcome processTask(GenerationPayloads.GenerationTask task) {
        Objects.requireNonNull(task, "task");
        Claim claim = transactions.inTransaction(() -> claim(task));
        if (claim.context() == null) {
            return claim.outcome();
        }
        GenerationWorkResult result;
        try {
            result = work.execute(claim.context());
            if (result == null) {
                result = GenerationWorkResult.failed(DEFAULT_FAILURE_CODE);
            }
        } catch (GenerationWorkFailure failure) {
            result = failure.retryable()
                    ? GenerationWorkResult.retryable(failure.failureCode())
                    : GenerationWorkResult.failed(failure.failureCode());
        } catch (RuntimeException unexpected) {
            // Unknown provider outcomes are not safe to retry: they may already have visible effects.
            result = GenerationWorkResult.failed(DEFAULT_FAILURE_CODE);
        }
        GenerationWorkResult finalResult = result;
        return transactions.inTransaction(() -> finish(claim.context(), finalResult));
    }

    private Claim claim(GenerationPayloads.GenerationTask task) {
        QaGenerationEntity probe = generations.findById(task.generationId()).orElse(null);
        if (probe == null) {
            return Claim.skipped(ProcessingOutcome.SKIPPED);
        }
        QaPorts.LockedQa locked = mutations.lockForGeneration(probe.sessionId(), probe.id(),
                probe.answerVersionId());
        if (locked == null) {
            return Claim.skipped(ProcessingOutcome.STALE);
        }
        QaGenerationEntity generation = generations.findLocked(probe.id(), probe.sessionId()).orElse(null);
        if (generation == null || generation.terminal()) {
            return Claim.skipped(ProcessingOutcome.SKIPPED);
        }
        if (generation.stageRevision() != task.stageRevision()
                || generation.dispatchNo() != task.dispatchNo()) {
            return Claim.skipped(ProcessingOutcome.STALE);
        }
        Instant now = clock.instant();
        if (!now.isBefore(generation.generationDeadline())) {
            failTimeoutInTx(generation, now);
            return Claim.skipped(ProcessingOutcome.TIMED_OUT);
        }
        Instant executionDeadline = now.plus(executionWindow);
        if (executionDeadline.isAfter(generation.generationDeadline())) {
            executionDeadline = generation.generationDeadline();
        }
        if (!generation.startExecution(task.stageRevision(), task.dispatchNo(), now, executionDeadline)) {
            return Claim.skipped(ProcessingOutcome.STALE);
        }
        List<QaPorts.MessageRef> ordered = new ArrayList<>();
        for (QaGenerationContextEntity row : contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generation.id())) {
            if (row.questionVersionId() != null) {
                ordered.add(QaPorts.MessageRef.user(row.questionVersionId()));
            } else {
                ordered.add(QaPorts.MessageRef.assistant(row.answerVersionId()));
            }
        }
        GenerationWorkContext context = new GenerationWorkContext(generation.id(), generation.sessionId(),
                generation.actorId(), generation.accessLevel(), generation.questionVersionId(),
                generation.answerVersionId(), generation.requestId(), ordered, generation.stage(),
                generation.stageRevision(), generation.dispatchNo(), generation.executionEpoch(),
                generation.streamAttemptId(),
                generation.streamProducerExecutionEpoch() == null
                        ? 0L : (long) generation.streamProducerExecutionEpoch(),
                generation.committedBatchNo(), generation.acceptedAt(), generation.generationDeadline(),
                generation.executionDeadline());
        return new Claim(ProcessingOutcome.PROCESSED, context);
    }

    private ProcessingOutcome finish(GenerationWorkContext context, GenerationWorkResult result) {
        QaPorts.LockedQa locked = mutations.lockForGeneration(context.sessionId(), context.generationId(),
                context.answerVersionId());
        QaGenerationEntity generation = generations.findLocked(context.generationId(), context.sessionId())
                .orElse(null);
        if (locked == null || generation == null || generation.terminal()) {
            return ProcessingOutcome.SKIPPED;
        }
        if (generation.executionEpoch() != context.executionEpoch()) {
            return ProcessingOutcome.STALE;
        }
        Instant now = clock.instant();
        if (!now.isBefore(generation.generationDeadline())) {
            failTimeoutInTx(generation, now);
            return ProcessingOutcome.TIMED_OUT;
        }
        if (result.terminalState() == GenerationState.FAILED && result.retryable()
                && !generation.hasStreamCommit() && generation.dispatchNo() < maxAttempts) {
            Instant availableAt = now.plus(retryDelay);
            if (availableAt.isBefore(generation.generationDeadline())
                    && generation.planRetry(generation.dispatchNo(), context.executionEpoch(), availableAt)) {
                outbox.dispatchGenerationInTx(generation.id(), generation.stageRevision(),
                        generation.dispatchNo(), availableAt);
                return ProcessingOutcome.RETRY_SCHEDULED;
            }
        }
        completeTerminalInTx(generation, result.terminalState(), result.failureCode(), now);
        return ProcessingOutcome.PROCESSED;
    }

    public ProcessingOutcome processDeadline(GenerationPayloads.Deadline deadline) {
        Objects.requireNonNull(deadline, "deadline");
        return transactions.inTransaction(() -> {
            QaGenerationEntity probe = generations.findById(deadline.generationId()).orElse(null);
            if (probe == null) {
                return ProcessingOutcome.SKIPPED;
            }
            QaPorts.LockedQa locked = mutations.lockForGeneration(probe.sessionId(), probe.id(),
                    probe.answerVersionId());
            QaGenerationEntity generation = generations.findLocked(probe.id(), probe.sessionId()).orElse(null);
            if (locked == null || generation == null || generation.terminal()) {
                return ProcessingOutcome.SKIPPED;
            }
            if (generation.generationDeadline().toEpochMilli() != deadline.deadlineEpochMs()) {
                return ProcessingOutcome.STALE;
            }
            Instant now = clock.instant();
            if (now.isBefore(generation.generationDeadline())) {
                return ProcessingOutcome.SKIPPED;
            }
            failTimeoutInTx(generation, now);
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
            Boolean changed = transactions.inTransaction(() -> expireOne(candidate.id(), now));
            if (Boolean.TRUE.equals(changed)) {
                handled++;
            }
        }
        return handled;
    }

    private boolean expireOne(UUID generationId, Instant now) {
        QaGenerationEntity probe = generations.findById(generationId).orElse(null);
        if (probe == null) {
            return false;
        }
        QaPorts.LockedQa locked = mutations.lockForGeneration(probe.sessionId(), probe.id(),
                probe.answerVersionId());
        QaGenerationEntity generation = generations.findLocked(probe.id(), probe.sessionId()).orElse(null);
        if (locked == null || generation == null || generation.terminal()
                || now.isBefore(generation.generationDeadline())) {
            return false;
        }
        failTimeoutInTx(generation, now);
        return true;
    }

    private void failTimeoutInTx(QaGenerationEntity generation, Instant now) {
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
            return;
        }
        if (stream.canCompleteFromReceiptInTx(generation.id(), generation.answerVersionId())) {
            completeTerminalInTx(generation, GenerationState.COMPLETED, null, now);
            return;
        }
        completeTerminalInTx(generation, GenerationState.FAILED, TIMEOUT_CODE, now);
    }

    private void completeTerminalInTx(QaGenerationEntity generation, GenerationState state,
            String failureCode, Instant endedAt) {
        if (generation.terminal()) {
            if (generation.state() != state) {
                throw new IllegalStateException("generation terminal state conflicts with the stream");
            }
            return;
        }
        long stageRevision = generation.stageRevision();
        int executionEpoch = generation.executionEpoch();
        try {
            stream.appendTerminalInTx(generation.sessionId(), generation.answerVersionId(), state.name(),
                    failureCode, endedAt);
        } catch (GenerationStreamPort.MissingCompletionCredentialException missing) {
            if (state != GenerationState.COMPLETED) {
                throw missing;
            }
            completeTerminalInTx(generation, GenerationState.FAILED, COMPLETION_CREDENTIAL_FAILURE,
                    endedAt);
            return;
        }
        // A real stream writer completes the answer and generation in its transaction; avoid
        // calling QaMutationPort.completeInTx a second time on that path.
        if (generation.terminal()) {
            if (generation.state() != state) {
                throw new IllegalStateException("generation terminal state conflicts with the stream");
            }
            return;
        }
        mutations.completeInTx(generation.id(), generation.answerVersionId(), state.name(), failureCode,
                endedAt);
        if (!generation.complete(state, endedAt, stageRevision, executionEpoch)) {
            throw new IllegalStateException("generation terminal CAS failed");
        }
    }

    private record Claim(ProcessingOutcome outcome, GenerationWorkContext context) {
        private static Claim skipped(ProcessingOutcome outcome) {
            return new Claim(outcome, null);
        }
    }
}
