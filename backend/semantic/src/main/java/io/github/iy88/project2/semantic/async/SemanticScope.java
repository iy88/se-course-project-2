package io.github.iy88.project2.semantic.async;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "semantic_compute_state")
@IdClass(SemanticScope.Key.class)
class SemanticScope {
    record Key(SemanticTaskType taskType, String scopeKey) implements Serializable { }

    @Id
    @Enumerated(EnumType.STRING)
    SemanticTaskType taskType;
    @Id
    String scopeKey;

    UUID recoveryEpoch;
    long dirtyRevision;
    long processedRevision;
    UUID activeBatchId;
    UUID pendingBatchId;
    boolean pendingRecoveryScan;
    Long pendingFromRevision;
    Long pendingToRevision;
    Instant pendingFirstDirtyAt;
    Instant pendingLastDirtyAt;
    Instant pendingDueAt;
    Instant pendingHardDueAt;
    String desiredCorpusGeneration;
    Long desiredCorpusRevision;

    protected SemanticScope() { }

    void updatePending(UUID pending, long from, Instant now, Duration window, Duration maxWait) {
        if (pendingBatchId == null) {
            pendingBatchId = pending;
            pendingFromRevision = from;
            pendingFirstDirtyAt = now;
            pendingHardDueAt = now.plus(maxWait);
            pendingLastDirtyAt = now;
        }
        pendingToRevision = dirtyRevision;
        pendingLastDirtyAt = latest(pendingLastDirtyAt, now);
        pendingDueAt = pendingRecoveryScan ? pendingFirstDirtyAt
                : earliest(pendingLastDirtyAt.plus(window), pendingHardDueAt);
    }

    void takePending(SemanticBatch batch, Instant now, Duration taskTimeout) {
        batch.capturedFromRevision = Math.max(pendingFromRevision, processedRevision + 1);
        batch.capturedToRevision = pendingToRevision;
        batch.windowFirstDirtyAt = pendingFirstDirtyAt;
        batch.windowLastDirtyAt = pendingLastDirtyAt;
        batch.windowHardDueAt = pendingHardDueAt;
        batch.corpusGeneration = desiredCorpusGeneration;
        batch.corpusRevision = desiredCorpusRevision;
        batch.recoveryScan = pendingRecoveryScan;
        batch.taskDeadlineAt = now.plus(taskTimeout);
        activeBatchId = pendingBatchId;
        clearPending();
    }

    void clearPending() {
        pendingBatchId = null;
        pendingRecoveryScan = false;
        pendingFromRevision = null;
        pendingToRevision = null;
        pendingFirstDirtyAt = null;
        pendingLastDirtyAt = null;
        pendingDueAt = null;
        pendingHardDueAt = null;
    }

    void target(String generation, Long revision) {
        if (generation != null && (!generation.equals(desiredCorpusGeneration)
                || desiredCorpusRevision == null || revision != null && revision > desiredCorpusRevision)) {
            desiredCorpusGeneration = generation;
            desiredCorpusRevision = revision;
        }
    }

    static Instant earliest(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    static Instant latest(Instant first, Instant second) {
        return first.isAfter(second) ? first : second;
    }
}
