package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Aggregate root for one accepted answer generation and its execution attempts. */
@Entity
@Table(name = "qa_generation", schema = "public")
public class QaGenerationEntity {
    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "session_id", nullable = false)
    private UUID sessionId;

    @Column(name = "question_version_id", nullable = false)
    private UUID questionVersionId;

    @Column(name = "answer_version_id", nullable = false, unique = true)
    private UUID answerVersionId;

    @Column(name = "actor_id", nullable = false)
    private UUID actorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "access_level", nullable = false)
    private AccessLevel accessLevel;

    @Column(name = "request_id", nullable = false)
    private UUID requestId;

    @Column(name = "payload_hash", nullable = false)
    private String payloadHash;

    @Embedded
    private QaGenerationOptionsColumns options;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false)
    private GenerationState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "stage", nullable = false)
    private GenerationStage stage;

    @Column(name = "stage_revision", nullable = false)
    private long stageRevision;

    @Column(name = "active_model_task_id")
    private UUID activeModelTaskId;

    @Column(name = "stream_attempt_id")
    private UUID streamAttemptId;

    @Column(name = "stream_producer_execution_epoch")
    private Integer streamProducerExecutionEpoch;

    @Column(name = "committed_batch_no", nullable = false)
    private long committedBatchNo;

    @Column(name = "generation_deadline", nullable = false)
    private Instant generationDeadline;

    @Column(name = "intake_deadline")
    private Instant intakeDeadline;

    @Column(name = "scheduled_deadline")
    private Instant scheduledDeadline;

    @Column(name = "accepted_at", nullable = false)
    private Instant acceptedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "dispatch_no", nullable = false)
    private int dispatchNo;

    @Column(name = "execution_epoch", nullable = false)
    private int executionEpoch;

    @Column(name = "execution_deadline")
    private Instant executionDeadline;

    protected QaGenerationEntity() {
    }

    public static QaGenerationEntity queued(UUID id, UUID sessionId, UUID questionVersionId,
            UUID answerVersionId, UUID actorId, AccessLevel accessLevel, UUID requestId, String payloadHash,
            Instant deadline, Instant acceptedAt, QaGenerationOptions.Resolved options) {
        QaGenerationEntity generation = new QaGenerationEntity();
        generation.id = Objects.requireNonNull(id, "id");
        generation.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        generation.questionVersionId = Objects.requireNonNull(questionVersionId, "questionVersionId");
        generation.answerVersionId = Objects.requireNonNull(answerVersionId, "answerVersionId");
        generation.actorId = Objects.requireNonNull(actorId, "actorId");
        generation.accessLevel = Objects.requireNonNull(accessLevel, "accessLevel");
        generation.requestId = Objects.requireNonNull(requestId, "requestId");
        if (payloadHash == null || payloadHash.isBlank()) {
            throw new IllegalArgumentException("payloadHash must not be blank");
        }
        generation.payloadHash = payloadHash;
        generation.options = new QaGenerationOptionsColumns(options);
        generation.state = GenerationState.QUEUED;
        generation.stage = GenerationStage.ACCEPTED;
        generation.generationDeadline = Objects.requireNonNull(deadline, "deadline");
        generation.acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
        if (!deadline.isAfter(acceptedAt)) {
            throw new IllegalArgumentException("generation deadline must be after acceptance");
        }
        generation.dispatchNo = 1;
        return generation;
    }

    public UUID id() { return id; }
    public UUID sessionId() { return sessionId; }
    public UUID questionVersionId() { return questionVersionId; }
    public UUID answerVersionId() { return answerVersionId; }
    public UUID actorId() { return actorId; }
    public AccessLevel accessLevel() { return accessLevel; }
    public UUID requestId() { return requestId; }
    public String payloadHash() { return payloadHash; }
    public QaGenerationOptions.Resolved generationOptions() {
        return Optional.ofNullable(options)
                .orElseThrow(() -> new IllegalStateException("generation options are missing")).resolved();
    }
    public GenerationState state() { return state; }
    public GenerationStage stage() { return stage; }
    public long stageRevision() { return stageRevision; }
    public UUID activeModelTaskId() { return activeModelTaskId; }
    public UUID streamAttemptId() { return streamAttemptId; }
    public Integer streamProducerExecutionEpoch() { return streamProducerExecutionEpoch; }
    public long committedBatchNo() { return committedBatchNo; }
    public Instant generationDeadline() { return generationDeadline; }
    public Instant intakeDeadline() { return intakeDeadline == null ? generationDeadline : intakeDeadline; }

    Instant scheduledDeadline() { return scheduledDeadline == null ? intakeDeadline() : scheduledDeadline; }
    void rescheduleDeadline() { scheduledDeadline = generationDeadline; }

    /** Called under the generation row lock, only on a new stage or newly committed stream data. */
    public void progress(Instant now) {
        if (state != GenerationState.RUNNING || !now.isBefore(generationDeadline)
                || executionDeadline == null || !now.isBefore(executionDeadline)) {
            return;
        }
        Instant next = now.plus(Duration.between(acceptedAt, intakeDeadline()));
        if (next.isAfter(generationDeadline)) {
            intakeDeadline = intakeDeadline();
            generationDeadline = next;
            executionDeadline = next;
        }
    }

    public Instant acceptedAt() { return acceptedAt; }
    public Instant endedAt() { return endedAt; }
    public int dispatchNo() { return dispatchNo; }
    public int executionEpoch() { return executionEpoch; }
    public Instant executionDeadline() { return executionDeadline; }

    public boolean terminal() {
        return state.terminal();
    }

    public boolean hasStreamCommit() {
        return committedBatchNo > 0;
    }

    /** Claims one delivery and increments the real execution epoch; terminal work is never revived. */
    public boolean startExecution(long expectedStageRevision, int expectedDispatchNo, Instant now,
            Instant executionDeadline) {
        if (terminal() || stageRevision != expectedStageRevision || dispatchNo != expectedDispatchNo) {
            return false;
        }
        if (executionDeadline == null || executionDeadline.isBefore(now)
                || executionDeadline.isAfter(generationDeadline)) {
            throw new IllegalArgumentException("execution deadline must lie within the generation deadline");
        }
        state = GenerationState.RUNNING;
        executionEpoch++;
        if (streamAttemptId == null || committedBatchNo == 0) {
            streamAttemptId = UUID.randomUUID();
            streamProducerExecutionEpoch = executionEpoch;
        }
        this.executionDeadline = executionDeadline;
        return true;
    }

    /** CAS advance used by stage workers; stale task/revision writes are rejected. */
    public boolean advanceStage(GenerationStage nextStage, UUID nextModelTaskId, long expectedStageRevision,
            UUID expectedModelTaskId) {
        if (terminal() || nextStage == GenerationStage.TERMINAL || stageRevision != expectedStageRevision
                || !Objects.equals(activeModelTaskId, expectedModelTaskId)) {
            return false;
        }
        stage = Objects.requireNonNull(nextStage, "nextStage");
        stageRevision++;
        activeModelTaskId = nextModelTaskId;
        return true;
    }

    public boolean bindStreamAttempt(UUID attemptId, int producerExecutionEpoch, long expectedStageRevision,
            int expectedExecutionEpoch) {
        if (terminal() || stageRevision != expectedStageRevision
                || executionEpoch != expectedExecutionEpoch || attemptId == null || producerExecutionEpoch < 0) {
            return false;
        }
        if (streamAttemptId != null && !streamAttemptId.equals(attemptId)
                && committedBatchNo > 0) {
            return false;
        }
        streamAttemptId = attemptId;
        streamProducerExecutionEpoch = producerExecutionEpoch;
        return true;
    }

    public boolean recordCommittedBatch(UUID attemptId, int expectedProducerExecutionEpoch, long batchNo) {
        if (terminal() || attemptId == null || streamAttemptId == null || !streamAttemptId.equals(attemptId)
                || streamProducerExecutionEpoch == null
                || streamProducerExecutionEpoch != expectedProducerExecutionEpoch
                || state != GenerationState.RUNNING) {
            return false;
        }
        if (batchNo == committedBatchNo) {
            return true;
        }
        if (batchNo != committedBatchNo + 1) {
            return false;
        }
        committedBatchNo = batchNo;
        return true;
    }

    public boolean markTerminalFromStream(String terminalState, String failureCode, Instant endedAt) {
        GenerationState target = GenerationState.terminalFromStream(terminalState);
        return target != null && !terminal() && finish(target, endedAt);
    }

    private boolean finish(GenerationState target, Instant endedAt) {
        state = target;
        stage = GenerationStage.TERMINAL;
        this.endedAt = endedAt;
        activeModelTaskId = null;
        executionDeadline = null;
        return true;
    }

    /**
     * Ensures a never-started generation owns a stream attempt so a terminal failure event can be
     * appended atomically; this runs only inside the terminal transaction.
     */
    public boolean prepareTerminalFailure() {
        if (terminal()) {
            return false;
        }
        if (state == GenerationState.QUEUED) {
            state = GenerationState.RUNNING;
        }
        if (streamAttemptId == null) {
            streamAttemptId = UUID.randomUUID();
        }
        if (streamProducerExecutionEpoch == null || streamProducerExecutionEpoch < 1) {
            streamProducerExecutionEpoch = Math.max(1, executionEpoch);
        }
        return state == GenerationState.RUNNING;
    }

    public boolean planRetry(int expectedDispatchNo, int expectedExecutionEpoch, Instant availableAt) {
        if (terminal() || dispatchNo != expectedDispatchNo || executionEpoch != expectedExecutionEpoch
                || committedBatchNo > 0 || !availableAt.isBefore(generationDeadline)) {
            return false;
        }
        dispatchNo++;
        state = GenerationState.QUEUED;
        executionDeadline = null;
        return true;
    }

    public boolean complete(GenerationState terminalState, Instant endedAt, long expectedStageRevision,
            int expectedExecutionEpoch) {
        if (terminalState == null || !terminalState.terminal() || terminal()
                || stageRevision != expectedStageRevision || executionEpoch != expectedExecutionEpoch
                || endedAt == null || endedAt.isBefore(acceptedAt)) {
            return false;
        }
        return finish(terminalState, endedAt);
    }
}
