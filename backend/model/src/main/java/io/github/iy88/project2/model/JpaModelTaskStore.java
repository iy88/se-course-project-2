package io.github.iy88.project2.model;

import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/** JPA-native task store; conditional row locks enforce monotonic execution generations. */
public class JpaModelTaskStore implements ModelTaskStore {
    private final EntityManager entities;

    public JpaModelTaskStore(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    @Transactional
    public boolean insert(ModelTask task) {
        int inserted = entities.createNativeQuery("""
                INSERT INTO public.model_task
                (id, caller, request_id, business_ref, operation, stage, provider, model, state,
                 deadline, dispatch_no, execution_epoch, execution_deadline, result_ref, created_at,
                 ended_at, payload_hash)
                VALUES (:id, :caller, :requestId, :businessRef, :operation, :stage, :provider, :model,
                        :state, :deadline, :dispatchNo, :executionEpoch, :executionDeadline, :resultRef,
                        :createdAt, :endedAt, :payloadHash)
                ON CONFLICT (caller, request_id) DO NOTHING
                """)
                .setParameter("id", task.id())
                .setParameter("caller", task.caller())
                .setParameter("requestId", task.requestId())
                .setParameter("businessRef", task.businessRef())
                .setParameter("operation", task.operation().name())
                .setParameter("stage", task.stage())
                .setParameter("provider", task.provider())
                .setParameter("model", task.model())
                .setParameter("state", task.state().name())
                .setParameter("deadline", task.deadline())
                .setParameter("dispatchNo", task.dispatchNo())
                .setParameter("executionEpoch", task.executionEpoch())
                .setParameter("executionDeadline", task.executionDeadline())
                .setParameter("resultRef", task.resultRef())
                .setParameter("createdAt", task.createdAt())
                .setParameter("endedAt", task.endedAt())
                .setParameter("payloadHash", task.payloadHash())
                .executeUpdate();
        if (inserted == 0) {
            return false;
        }
        for (ModelTask.Item item : task.items()) {
            entities.createNativeQuery("""
                    INSERT INTO public.model_task_item
                    (id, task_id, ordinal, input_ref, state, attempt_count, result_ref, failure_code)
                    VALUES (:id, :taskId, :ordinal, :inputRef, :state, :attemptCount, :resultRef, :failureCode)
                    """).setParameter("id", item.id()).setParameter("taskId", task.id())
                    .setParameter("ordinal", item.ordinal()).setParameter("inputRef", item.inputRef())
                    .setParameter("state", item.itemState().name()).setParameter("attemptCount", item.attemptCount())
                    .setParameter("resultRef", item.resultRef()).setParameter("failureCode", item.failureCode())
                    .executeUpdate();
        }
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ModelTask> find(UUID taskId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT id, caller, request_id, business_ref, operation, stage, provider, model, state,
                       deadline, dispatch_no, execution_epoch, execution_deadline, result_ref, created_at,
                       ended_at, payload_hash
                FROM public.model_task WHERE id = :id
                """).setParameter("id", taskId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toTask((Object[]) rows.getFirst(), items(taskId)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ModelTask> findByCallerRequest(String caller, UUID requestId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT id FROM public.model_task WHERE caller = :caller AND request_id = :requestId
                """).setParameter("caller", caller).setParameter("requestId", requestId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return find((UUID) rows.getFirst());
    }

    @Override
    @Transactional
    public Optional<ModelTask> claim(UUID taskId, Instant now, Instant executionDeadline) {
        List<?> rows = entities.createNativeQuery("""
                SELECT id, caller, request_id, business_ref, operation, stage, provider, model, state,
                       deadline, dispatch_no, execution_epoch, execution_deadline, result_ref, created_at,
                       ended_at, payload_hash
                FROM public.model_task WHERE id = :id FOR UPDATE
                """).setParameter("id", taskId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = (Object[]) rows.getFirst();
        String state = (String) row[8];
        Instant deadline = toInstant(row[9]);
        Instant leaseDeadline = toInstant(row[12]);
        if (!validClaimWindow(now, deadline, executionDeadline)) {
            return Optional.empty();
        }
        Instant boundedDeadline = executionDeadline.isAfter(deadline) ? deadline : executionDeadline;
        if (!boundedDeadline.isAfter(now)) {
            return Optional.empty();
        }
        if (!claimable(state, leaseDeadline, now)) {
            return Optional.empty();
        }
        entities.createNativeQuery("""
                UPDATE public.model_task
                SET state = 'RUNNING', dispatch_no = dispatch_no + 1,
                    execution_epoch = execution_epoch + 1, execution_deadline = :executionDeadline,
                    ended_at = NULL
                WHERE id = :id
                """).setParameter("executionDeadline", boundedDeadline).setParameter("id", taskId)
                .executeUpdate();
        return find(taskId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean verifyExecution(UUID taskId, long executionEpoch, Instant now) {
        Number count = (Number) entities.createNativeQuery("""
                SELECT count(*) FROM public.model_task
                WHERE id = :id AND execution_epoch = :epoch
                  AND state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT')
                  AND deadline > :now
                  AND (execution_deadline IS NULL OR execution_deadline > :now)
                """).setParameter("id", taskId).setParameter("epoch", executionEpoch)
                .setParameter("now", now).getSingleResult();
        return count.longValue() > 0;
    }

    @Override
    @Transactional
    public boolean complete(UUID taskId, long executionEpoch, ModelTask.State state, String resultRef,
            Instant endedAt) {
        if (endedAt == null) {
            return false;
        }
        List<?> rows = entities.createNativeQuery("""
                SELECT state, execution_epoch, result_ref, deadline, execution_deadline
                FROM public.model_task WHERE id = :id FOR UPDATE
                """).setParameter("id", taskId).getResultList();
        if (rows.isEmpty()) {
            return false;
        }
        Object[] row = (Object[]) rows.getFirst();
        String currentState = (String) row[0];
        long currentEpoch = ((Number) row[1]).longValue();
        String currentResult = (String) row[2];
        Instant deadline = toInstant(row[3]);
        Instant leaseDeadline = toInstant(row[4]);
        if (isTerminal(currentState)) {
            // Equal completion replays are accepted after the lease; no state or timestamp changes.
            return currentEpoch == executionEpoch && currentState.equals(state.name())
                    && java.util.Objects.equals(currentResult, resultRef);
        }
        if (currentEpoch != executionEpoch || deadline == null || !endedAt.isBefore(deadline)
                || leaseDeadline != null && !endedAt.isBefore(leaseDeadline)) {
            return false;
        }
        return entities.createNativeQuery("""
                UPDATE public.model_task
                SET state = :state, result_ref = :resultRef, ended_at = :endedAt
                WHERE id = :id AND execution_epoch = :epoch
                  AND state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT')
                  AND deadline > :endedAt
                  AND (execution_deadline IS NULL OR execution_deadline > :endedAt)
                """).setParameter("state", state.name()).setParameter("resultRef", resultRef)
                .setParameter("endedAt", endedAt).setParameter("id", taskId)
                .setParameter("epoch", executionEpoch).executeUpdate() > 0;
    }

    @Override
    @Transactional
    public boolean markRetryWait(UUID taskId, long executionEpoch, Instant nextAttemptAt) {
        if (nextAttemptAt == null) {
            return false;
        }
        return entities.createNativeQuery("""
                UPDATE public.model_task
                SET state = 'RETRY_WAIT', execution_deadline = :nextAttemptAt, ended_at = NULL
                WHERE id = :id AND execution_epoch = :epoch
                  AND state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT') AND deadline > :nextAttemptAt
                """).setParameter("nextAttemptAt", nextAttemptAt).setParameter("id", taskId)
                .setParameter("epoch", executionEpoch).executeUpdate() > 0;
    }

    private List<ModelTask.Item> items(UUID taskId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT id, task_id, ordinal, input_ref, state, attempt_count, result_ref, failure_code
                FROM public.model_task_item WHERE task_id = :taskId ORDER BY ordinal
                """).setParameter("taskId", taskId).getResultList();
        List<ModelTask.Item> items = new ArrayList<>();
        for (Object raw : rows) {
            Object[] row = (Object[]) raw;
            items.add(new ModelTask.Item((UUID) row[0], (UUID) row[1], ((Number) row[2]).intValue(),
                    (String) row[3], ModelTask.ItemState.valueOf((String) row[4]),
                    ((Number) row[5]).intValue(), (String) row[6], (String) row[7]));
        }
        return items;
    }

    private static boolean validClaimWindow(Instant now, Instant deadline, Instant executionDeadline) {
        return now != null && deadline != null && now.isBefore(deadline)
                && executionDeadline != null && executionDeadline.isAfter(now);
    }

    private static boolean claimable(String state, Instant leaseDeadline, Instant now) {
        if ("QUEUED".equals(state)) {
            return true;
        }
        if ("RETRY_WAIT".equals(state)) {
            return leaseDeadline != null && !leaseDeadline.isAfter(now);
        }
        return "RUNNING".equals(state) && (leaseDeadline == null || !leaseDeadline.isAfter(now));
    }

    private static ModelTask toTask(Object[] row, List<ModelTask.Item> items) {
        return new ModelTask((UUID) row[0], (String) row[1], (UUID) row[2], (String) row[3],
                io.github.iy88.project2.contracts.course.ModelUsagePort.Operation.valueOf((String) row[4]),
                (String) row[5], (String) row[6], (String) row[7], ModelTask.State.valueOf((String) row[8]),
                toInstant(row[9]), ((Number) row[10]).longValue(), ((Number) row[11]).longValue(),
                toInstant(row[12]), (String) row[13], toInstant(row[14]), toInstant(row[15]),
                (String) row[16], items);
    }

    private static boolean isTerminal(String state) {
        return "SUCCEEDED".equals(state) || "PARTIAL_FAILED".equals(state) || "FAILED".equals(state);
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        return null;
    }
}
