package io.github.iy88.project2.semantic.async;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "semantic_compute_batch")
class SemanticBatch {
    enum BatchStatus {
        PENDING, RUNNING, READY, RETRY_WAIT, SUCCEEDED, DISCARDED, FAILED
    }

    @Id
    UUID batchId;
    @Enumerated(EnumType.STRING)
    SemanticTaskType taskType;
    String scopeKey;
    @Enumerated(EnumType.STRING)
    BatchStatus computeBatchStatus;
    UUID recoveryEpoch;
    Long capturedFromRevision;
    Long capturedToRevision;
    Instant windowFirstDirtyAt;
    Instant windowLastDirtyAt;
    Instant windowHardDueAt;
    String corpusGeneration;
    Long corpusRevision;
    boolean recoveryScan;
    int dispatchNo;
    long executionEpoch;
    UUID executionAttemptId;
    int attemptCount;
    Instant attemptStartedAt;
    Instant attemptDeadlineAt;
    Instant taskDeadlineAt;
    Instant retryAt;
    @JdbcTypeCode(SqlTypes.JSON)
    String checkpoint;
    String lastErrorCode;

    protected SemanticBatch() { }

    SemanticBatch(UUID batchId, SemanticScope scope) {
        this.batchId = batchId;
        this.taskType = scope.taskType;
        this.scopeKey = scope.scopeKey;
        this.recoveryEpoch = scope.recoveryEpoch;
        this.computeBatchStatus = BatchStatus.PENDING;
    }

    void startAttempt(Instant now, Duration duration) {
        computeBatchStatus = BatchStatus.RUNNING;
        executionEpoch++;
        executionAttemptId = UUID.randomUUID();
        attemptCount++;
        attemptStartedAt = now;
        attemptDeadlineAt = SemanticScope.earliest(now.plus(duration), taskDeadlineAt);
    }

    boolean terminal() {
        return switch (computeBatchStatus) {
            case SUCCEEDED, DISCARDED, FAILED -> true;
            default -> false;
        };
    }
}
