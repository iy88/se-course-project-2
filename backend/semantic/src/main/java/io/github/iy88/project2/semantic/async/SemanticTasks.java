package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.semantic.SemanticSettings;
import io.github.iy88.project2.semantic.async.SemanticBatch.BatchStatus;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public final class SemanticTasks implements SemanticDirty {
    private static final String SOURCE_UNAVAILABLE = "SOURCE_MANIFEST_UNAVAILABLE";
    public enum Settlement {
        ACK, DEFER, CLOSE
    }

    public record Attempt(UUID batchId, UUID recoveryEpoch, int dispatchNo, long executionEpoch,
            UUID executionAttemptId, Instant deadline, SemanticTaskType type, String scopeKey,
            long capturedFrom, long capturedTo, String generation, Long corpusRevision, String checkpoint) { }

    public record Claim(Settlement settlement, Attempt attempt) { }

    // Only marks made synchronously by a fenced recovery page inherit its scheduling policy.
    private final ScopedValue<Boolean> recoveryPage = ScopedValue.newInstance();
    private final SemanticTaskStore store;
    private final SemanticSettings settings;
    private final Clock clock;

    public SemanticTasks(EntityManager entities, OutboxStore outbox, RuntimeStateStore runtime,
            SemanticSettings settings, Clock clock) {
        this.store = new SemanticTaskStore(entities, outbox, runtime);
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public boolean updating(SemanticTaskType type, String scopeKey) {
        return settings.enabled() && store.updating(type, scopeKey);
    }

    @Override
    public NetworkState networkState(String generation) {
        return settings.enabled() ? store.networkState(generation) : NetworkState.IDLE;
    }

    @Override
    public boolean dispatchLearner(String generation, long corpusRevision, UUID accountId, UUID batchId) {
        if (!store.recordLearner(generation, corpusRevision, accountId, batchId, clock)) {
            return false;
        }
        mark(SemanticTaskType.PERSONAL, accountId.toString(), generation, corpusRevision);
        return true;
    }

    @Override
    public void mark(SemanticTaskType type, String scopeKey, String generation, Long corpusRevision) {
        mark(type, scopeKey, generation, corpusRevision, recoveryPage.orElse(false));
    }

    @Override
    public void bootstrap() {
        mark(SemanticTaskType.VECTOR, "*", null, null, true);
    }

    @Override
    public void awaitFirstPublication(UUID courseId) {
        if (!settings.enabled()) {
            return;
        }
        var scope = lockedScope(SemanticTaskType.VECTOR, courseId.toString());
        if (scope.pendingBatchId == null && scope.activeBatchId == null && scope.processedRevision == 0) {
            scope.pendingRecoveryScan = true;
        } else if (scope.pendingBatchId != null || scope.activeBatchId != null) {
            // The publication event beat the scan commit. Reconcile the already registered work now.
            register(scope, true);
        }
    }

    @Override
    public void markRecovery(String generation, long corpusRevision) {
        mark(SemanticTaskType.CORPUS, generation, generation, corpusRevision, true);
    }

    private void mark(SemanticTaskType type, String scopeKey, String generation, Long corpusRevision,
            boolean recoveryScan) {
        if (!settings.enabled()) {
            return;
        }
        var scope = lockedScope(type, scopeKey);
        scope.target(generation, corpusRevision);
        register(scope, recoveryScan);
    }

    private SemanticScope lockedScope(SemanticTaskType type, String scopeKey) {
        AsyncRuntimeState runtime = store.gate();
        if (runtime.gateState() != AsyncRuntimeState.GateState.OPEN) {
            throw new IllegalStateException("Semantic computation is fenced");
        }
        UUID epoch = runtime.recoveryEpoch();
        SemanticScope scope = store.ensureScope(type, scopeKey, epoch);
        if (!scope.recoveryEpoch.equals(epoch)) {
            invalidatePriorEpoch(scope, epoch);
        }
        return scope;
    }

    private void register(SemanticScope scope, boolean recoveryScan) {
        scope.pendingRecoveryScan |= recoveryScan;
        scope.dirtyRevision++;
        updatePending(scope, clock.instant());
    }

    private void invalidatePriorEpoch(SemanticScope scope, UUID epoch) {
        retire(store.batch(scope.activeBatchId));
        retire(store.batch(scope.pendingBatchId));
        scope.recoveryEpoch = epoch;
        scope.activeBatchId = null;
        scope.clearPending();
        scope.desiredCorpusGeneration = null;
        scope.desiredCorpusRevision = null;
        store.flush();
    }

    private static void retire(SemanticBatch batch) {
        if (batch != null && !batch.terminal()) {
            batch.computeBatchStatus = BatchStatus.DISCARDED;
            batch.checkpoint = null;
            batch.lastErrorCode = "RECOVERY_EPOCH_CHANGED";
        }
    }

    private void updatePending(SemanticScope scope, Instant now) {
        SemanticBatch pending = scope.pendingBatchId == null ? store.newBatch(scope) : null;
        long from = scope.processedRevision + 1;
        if (pending != null && scope.activeBatchId != null) {
            from = store.batch(scope.activeBatchId).capturedToRevision + 1;
        }
        Instant previousDue = scope.pendingDueAt;
        scope.updatePending(pending == null ? scope.pendingBatchId : pending.batchId, from, now,
                settings.window(scope.taskType), settings.maxWait(scope.taskType));
        if (scope.activeBatchId == null && (pending != null || scope.pendingDueAt.isBefore(previousDue))) {
            // Advancing a delayed outbox wake requires a new dispatch number to fence the old one.
            store.dispatch(pending == null ? store.batch(scope.pendingBatchId) : pending, scope.pendingDueAt);
        }
    }

    public Claim claim(MessageEnvelope envelope, boolean redelivered) {
        Settlement gate = checkGate(envelope.recoveryEpoch());
        if (gate != null) {
            return new Claim(gate, null);
        }
        SemanticScope scope = store.scopeFor(envelope.eventOrTaskId());
        if (scope == null || !scope.recoveryEpoch.equals(envelope.recoveryEpoch())) {
            return new Claim(Settlement.ACK, null);
        }
        SemanticBatch batch = store.batch(envelope.eventOrTaskId());
        if (!matchesDispatch(batch, envelope)) {
            return new Claim(Settlement.ACK, null);
        }
        Instant now = clock.instant();
        if (batch.computeBatchStatus == BatchStatus.PENDING) {
            Claim pending = preparePending(scope, batch, now);
            if (pending != null) {
                return pending;
            }
        } else {
            Claim active = prepareActive(scope, batch, now, redelivered);
            if (active != null) {
                return active;
            }
        }
        batch.startAttempt(now, settings.executionAttemptTimeout());
        return new Claim(null, new Attempt(batch.batchId, batch.recoveryEpoch, batch.dispatchNo, batch.executionEpoch,
                batch.executionAttemptId, batch.attemptDeadlineAt, batch.taskType, batch.scopeKey,
                batch.capturedFromRevision, batch.capturedToRevision, batch.corpusGeneration, batch.corpusRevision,
                batch.checkpoint));
    }

    private Settlement checkGate(UUID epoch) {
        AsyncRuntimeState runtime = store.gate();
        if (!runtime.recoveryEpoch().equals(epoch)) {
            return Settlement.ACK;
        }
        return runtime.gateState() == AsyncRuntimeState.GateState.OPEN ? null : Settlement.DEFER;
    }

    private static boolean matchesDispatch(SemanticBatch batch, MessageEnvelope envelope) {
        return batch != null && !batch.terminal() && batch.recoveryEpoch.equals(envelope.recoveryEpoch())
                && batch.dispatchNo == envelope.dispatchNo() && batch.batchId.equals(envelope.sourceId())
                && batch.batchId.toString().equals(envelope.payloadRef())
                && batch.taskType.name().equals(envelope.sourceType())
                && SemanticTopology.taskKey(batch.taskType.route(), SemanticTopology.shard(batch.scopeKey))
                        .equals(envelope.routingKey());
    }

    private Claim preparePending(SemanticScope scope, SemanticBatch batch, Instant now) {
        if (scope.activeBatchId != null || !batch.batchId.equals(scope.pendingBatchId)) {
            return new Claim(Settlement.ACK, null);
        }
        if (now.isBefore(scope.pendingDueAt)) {
            store.dispatch(batch, scope.pendingDueAt);
            return new Claim(Settlement.ACK, null);
        }
        scope.takePending(batch, now, settings.taskTimeout());
        return null;
    }

    private Claim prepareActive(SemanticScope scope, SemanticBatch batch, Instant now, boolean redelivered) {
        if (!batch.batchId.equals(scope.activeBatchId)) {
            return new Claim(Settlement.ACK, null);
        }
        if (batch.computeBatchStatus == BatchStatus.RUNNING && !redelivered) {
            return new Claim(Settlement.CLOSE, null);
        }
        if (batch.computeBatchStatus != BatchStatus.RUNNING && now.isBefore(batch.retryAt)) {
            return new Claim(Settlement.DEFER, null);
        }
        if (!mayAttempt(batch, now)) {
            fail(scope, batch, now, SOURCE_UNAVAILABLE.equals(batch.lastErrorCode)
                    ? SOURCE_UNAVAILABLE : "EXECUTION_LIMIT");
            return new Claim(Settlement.ACK, null);
        }
        return null;
    }

    public Settlement commit(Attempt attempt, PreparedPage prepared) {
        Settlement gate = checkGate(attempt.recoveryEpoch());
        if (gate != null) {
            return gate;
        }
        SemanticScope scope = store.scope(attempt.type(), attempt.scopeKey());
        SemanticBatch batch = store.batch(attempt.batchId());
        if (!owns(scope, batch, attempt)) {
            return Settlement.CLOSE;
        }
        checkDeadline(attempt);
        PageResult result;
        try {
            result = Objects.requireNonNull(ScopedValue.where(recoveryPage, batch.recoveryScan).call(prepared::commit));
        } catch (GuardedWork.Unavailable lost) {
            throw lost;
        } catch (RuntimeException failure) {
            throw new PageWriteFailure(failure);
        }
        Instant now = clock.instant();
        switch (result.outcome()) {
            case COMPLETE -> finish(scope, batch, now);
            case DISCARD -> discard(scope, batch, now);
            case NEXT -> continuePage(batch, result.checkpoint(), now);
            case SOURCE_UNAVAILABLE -> retryOrFail(scope, batch, now, SOURCE_UNAVAILABLE);
        }
        store.flush();
        checkDeadline(attempt);
        return Settlement.ACK;
    }

    public Settlement retry(Attempt attempt) {
        Settlement gate = checkGate(attempt.recoveryEpoch());
        if (gate != null) {
            return gate;
        }
        SemanticScope scope = store.scope(attempt.type(), attempt.scopeKey());
        SemanticBatch batch = store.batch(attempt.batchId());
        if (!owns(scope, batch, attempt)) {
            return Settlement.CLOSE;
        }
        checkDeadline(attempt);
        retryOrFail(scope, batch, clock.instant(), "PAGE_FAILED");
        store.flush();
        checkDeadline(attempt);
        return Settlement.ACK;
    }

    private void retryOrFail(SemanticScope scope, SemanticBatch batch, Instant now, String cause) {
        long delay = switch (batch.attemptCount) {
            case 1 -> 5;
            case 2 -> 30;
            default -> 120;
        };
        Instant retryAt = now.plusSeconds(delay);
        if (mayAttempt(batch, retryAt)) {
            batch.computeBatchStatus = BatchStatus.RETRY_WAIT;
            batch.lastErrorCode = cause;
            batch.retryAt = retryAt;
            store.dispatch(batch, retryAt);
        } else {
            fail(scope, batch, now, cause);
        }
    }

    private static boolean owns(SemanticScope scope, SemanticBatch batch, Attempt attempt) {
        return batch != null && scope != null && batch.batchId.equals(scope.activeBatchId)
                && batch.computeBatchStatus == BatchStatus.RUNNING
                && scope.recoveryEpoch.equals(attempt.recoveryEpoch())
                && batch.recoveryEpoch.equals(attempt.recoveryEpoch())
                && batch.dispatchNo == attempt.dispatchNo() && batch.executionEpoch == attempt.executionEpoch()
                && batch.executionAttemptId.equals(attempt.executionAttemptId())
                && batch.capturedFromRevision == attempt.capturedFrom()
                && batch.capturedToRevision == attempt.capturedTo();
    }

    private void checkDeadline(Attempt attempt) {
        GuardedWork.checkCurrent();
        if (!clock.instant().isBefore(attempt.deadline())) {
            throw new AttemptExpired();
        }
    }

    private boolean mayAttempt(SemanticBatch batch, Instant now) {
        return batch.attemptCount < settings.executionMaxAttempts() && now.isBefore(batch.taskDeadlineAt);
    }

    private void finish(SemanticScope scope, SemanticBatch batch, Instant now) {
        batch.computeBatchStatus = BatchStatus.SUCCEEDED;
        batch.lastErrorCode = null;
        batch.checkpoint = null;
        scope.processedRevision = batch.capturedToRevision;
        scope.activeBatchId = null;
        dispatchPending(scope, now);
    }

    private void discard(SemanticScope scope, SemanticBatch batch, Instant now) {
        batch.computeBatchStatus = BatchStatus.DISCARDED;
        batch.checkpoint = null;
        batch.lastErrorCode = "SOURCE_MANIFEST_CHANGED";
        scope.activeBatchId = null;
        scope.pendingRecoveryScan |= batch.recoveryScan;
        if (scope.pendingBatchId == null) {
            updatePending(scope, now);
        } else {
            scope.pendingFromRevision = scope.processedRevision + 1;
            dispatchPending(scope, now);
        }
    }

    private void continuePage(SemanticBatch batch, String checkpoint, Instant now) {
        batch.computeBatchStatus = BatchStatus.READY;
        batch.lastErrorCode = null;
        batch.checkpoint = checkpoint;
        batch.retryAt = now;
        batch.attemptCount = 0;
        store.dispatch(batch, now);
    }

    private void fail(SemanticScope scope, SemanticBatch batch, Instant now, String cause) {
        batch.computeBatchStatus = BatchStatus.FAILED;
        batch.checkpoint = null;
        batch.lastErrorCode = cause;
        scope.activeBatchId = null;
        store.deadLetter(batch, now);
        if (scope.pendingBatchId != null) {
            scope.pendingRecoveryScan |= batch.recoveryScan;
            scope.pendingFromRevision = scope.processedRevision + 1;
        }
        dispatchPending(scope, now);
    }

    private void dispatchPending(SemanticScope scope, Instant now) {
        if (scope.pendingBatchId != null) {
            store.dispatch(store.batch(scope.pendingBatchId), SemanticScope.latest(now, scope.pendingDueAt));
        }
    }

    public static final class AttemptExpired extends RuntimeException { }

    public static final class PageWriteFailure extends RuntimeException {
        PageWriteFailure(RuntimeException cause) {
            super(cause);
        }
    }
}
