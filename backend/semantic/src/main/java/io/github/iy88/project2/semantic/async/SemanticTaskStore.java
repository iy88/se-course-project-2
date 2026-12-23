package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.contracts.semantic.SemanticTopology;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.UUID;

final class SemanticTaskStore {
    private final EntityManager entities;
    private final OutboxStore outbox;
    private final RuntimeStateStore runtime;

    SemanticTaskStore(EntityManager entities, OutboxStore outbox, RuntimeStateStore runtime) {
        this.entities = entities;
        this.outbox = outbox;
        this.runtime = runtime;
    }

    AsyncRuntimeState gate() {
        return runtime.lockCurrent()
                .orElseThrow(() -> new IllegalStateException("Async runtime state is not initialized"));
    }

    boolean current(UUID epoch) {
        return runtime.current().filter(state -> epoch.equals(state.recoveryEpoch())).isPresent();
    }

    SemanticScope scope(SemanticTaskType type, String scopeKey) {
        return entities.find(SemanticScope.class, new SemanticScope.Key(type, scopeKey),
                LockModeType.PESSIMISTIC_WRITE);
    }

    SemanticScope ensureScope(SemanticTaskType type, String scopeKey, UUID epoch) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Dirty registration requires an active transaction");
        }
        SemanticScope scope = scope(type, scopeKey);
        if (scope == null) {
            // Concurrent first registration needs an atomic insert before taking the scope row lock.
            entities.createNativeQuery("""
                    INSERT INTO public.semantic_compute_state (task_type, scope_key, recovery_epoch)
                    VALUES (:type, :scope, :epoch)
                    ON CONFLICT (task_type, scope_key) DO NOTHING
                    """)
                    .setParameter("type", type.name())
                    .setParameter("scope", scopeKey)
                    .setParameter("epoch", epoch)
                    .executeUpdate();
            scope = scope(type, scopeKey);
        }
        return scope;
    }

    boolean updating(SemanticTaskType type, String scopeKey) {
        var scope = entities.find(SemanticScope.class, new SemanticScope.Key(type, scopeKey));
        return scope != null && (scope.pendingBatchId != null || scope.activeBatchId != null)
                && current(scope.recoveryEpoch);
    }

    SemanticScope scopeFor(UUID batchId) {
        return entities.createQuery("""
                SELECT b.taskType, b.scopeKey FROM SemanticBatch b WHERE b.batchId = :batchId
                """, Object[].class)
                .setParameter("batchId", batchId)
                .getResultList()
                .stream().findFirst()
                .map(row -> scope((SemanticTaskType) row[0], (String) row[1]))
                .orElse(null);
    }

    SemanticBatch batch(UUID batchId) {
        return batchId == null ? null : entities.find(SemanticBatch.class, batchId, LockModeType.PESSIMISTIC_WRITE);
    }

    SemanticBatch newBatch(SemanticScope scope) {
        var batch = new SemanticBatch(UUID.randomUUID(), scope);
        entities.persist(batch);
        return batch;
    }

    void dispatch(SemanticBatch batch, Instant when) {
        batch.dispatchNo++;
        String route = SemanticTopology.taskKey(batch.taskType.route(), SemanticTopology.shard(batch.scopeKey));
        publish(batch, batch.batchId, SemanticTopology.TASK_EXCHANGE, route, batch.dispatchNo, when);
    }

    void deadLetter(SemanticBatch batch, Instant when) {
        UUID deadId = UUID.nameUUIDFromBytes(("semantic-failure:" + batch.batchId)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        publish(batch, deadId, SemanticTopology.DEAD_EXCHANGE, SemanticTopology.DEAD_ROUTE, 1, when);
    }

    private void publish(SemanticBatch batch, UUID taskId, String exchange, String route, int dispatch, Instant when) {
        UUID id = batch.batchId;
        String payloadRef = id.toString();
        var envelope = new MessageEnvelope(UUID.randomUUID(), batch.recoveryEpoch, MessageKind.TASK,
                "1", "semantic", batch.taskType.name(), id, 1, taskId, exchange,
                route, dispatch, payloadRef, null, null);
        outbox.persist(new MessageIntent(envelope, payloadRef + ":" + dispatch + ":" + route, when));
    }

    boolean recordLearner(String generation, long revision, UUID accountId, UUID batchId, Clock clock) {
        // The uniqueness claim and checkpoint are committed together; JPQL has no ON CONFLICT.
        return entities.createNativeQuery("""
                INSERT INTO public.semantic_recommend_dispatch_receipt
                    (model_generation, corpus_revision, account_id, batch_id, registered_at)
                VALUES (:generation, :revision, :account, :batch, :now)
                ON CONFLICT (model_generation, corpus_revision, account_id) DO NOTHING
                """)
                .setParameter("generation", generation)
                .setParameter("revision", revision)
                .setParameter("account", accountId)
                .setParameter("batch", batchId)
                .setParameter("now", Timestamp.from(clock.instant()))
                .executeUpdate() == 1;
    }

    void flush() {
        entities.flush();
    }
}
