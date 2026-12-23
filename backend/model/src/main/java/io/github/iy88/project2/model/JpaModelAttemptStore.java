package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * JPA-native persistence for model attempts. Native SQL is used because the one-time outbound
 * transition, rate snapshot and recovery scan require conditional updates and PostgreSQL locks
 * that JPQL cannot express.
 */
public class JpaModelAttemptStore implements ModelAttemptStore {
    private final EntityManager entities;
    private final ModelTaskStore tasks;

    public JpaModelAttemptStore(EntityManager entities) {
        this.entities = Objects.requireNonNull(entities);
        this.tasks = new JpaModelTaskStore(entities);
    }

    @Override
    @Transactional
    public ModelBudgetPort.Authorization prepareAuthorized(PreparedCall call,
            ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget) {
        return prepareAuthorized(call, request, budget, null);
    }

    @Override
    @Transactional
    public ModelBudgetPort.Authorization prepareStreamingTaskAuthorized(ModelTask task, PreparedCall call,
            ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget) {
        Objects.requireNonNull(task);
        if (!task.id().equals(call.taskId()) || task.executionEpoch() != call.executionEpoch()
                || task.items().size() != 1 || !task.items().getFirst().id().equals(call.itemId())) {
            throw new IllegalArgumentException("Model task and attempt binding do not match");
        }
        return prepareAuthorized(call, request, budget, task);
    }

    private ModelBudgetPort.Authorization prepareAuthorized(PreparedCall call,
            ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget, ModelTask streamingTask) {
        if (attemptExists(call.callId())) {
            throw new ModelCallRejectedException(ModelCallRejectedException.Code.DUPLICATE_CALL, null);
        }
        ModelBudgetPort.Decision decision = budget.authorize(request);
        if (decision instanceof ModelBudgetPort.AlreadyAuthorized already) {
            throw new ModelCallRejectedException(ModelCallRejectedException.Code.ALREADY_AUTHORIZED, already);
        }
        if (!(decision instanceof ModelBudgetPort.Authorized authorized)) {
            throw new ModelCallRejectedException(ModelCallRejectedException.Code.BUDGET_DENIED, decision);
        }
        if (streamingTask != null && !tasks.insert(streamingTask)) {
            throw new ModelCallRejectedException(ModelCallRejectedException.Code.DUPLICATE_CALL, null);
        }
        verifyExecution(call);
        ModelBudgetPort.Authorization authorization = authorized.authorization();
        ModelCosting.Rates rates = authorization.tokenCreditRates() == null
                ? call.rates() : authorization.tokenCreditRates();
        Instant authorizedAt = authorization.authorizedAt() == null ? call.startedAt()
                : authorization.authorizedAt();
        int inserted = entities.createNativeQuery("""
                INSERT INTO public.model_attempt
                (call_id, provider, model, operation, purpose, started_at, outcome, input_count, dimensions,
                 retry_of_call_id, request_key, task_id, item_id, answer_version_id, execution_epoch,
                 outbound_state, account_id, budget_mode, pricing_version, estimated_cost,
                 budget_reservation_id, authorized_at, send_before, provider_permit_ref,
                 provider_permit_expires_at, input_credit_rate, output_credit_rate, cache_hit_credit_rate)
                VALUES (:callId, :provider, :model, :operation, :purpose, :startedAt, 'PREPARED',
                        :inputCount, :dimensions, :retryOfCallId, :requestKey, :taskId, :itemId,
                        :answerVersionId, :executionEpoch, 'AUTHORIZED', :accountId, :budgetMode,
                        :pricingVersion, :estimatedCost, :reservationId, :authorizedAt, :sendBefore,
                        :permitRef, :permitExpiresAt, :inputRate, :outputRate, :cacheRate)
                ON CONFLICT (call_id) DO NOTHING
                """)
                .setParameter("callId", call.callId())
                .setParameter("provider", call.provider())
                .setParameter("model", call.model())
                .setParameter("operation", call.operation().name())
                .setParameter("purpose", call.purpose().name())
                .setParameter("startedAt", call.startedAt())
                .setParameter("inputCount", call.inputCount())
                .setParameter("dimensions", call.dimensions())
                .setParameter("retryOfCallId", call.retryOfCallId())
                .setParameter("requestKey", call.requestKey())
                .setParameter("taskId", call.taskId())
                .setParameter("itemId", call.itemId())
                .setParameter("answerVersionId", call.answerVersionId())
                .setParameter("executionEpoch", call.executionEpoch())
                .setParameter("accountId", authorization.accountId())
                .setParameter("budgetMode", authorization.budgetMode().name())
                .setParameter("pricingVersion", authorization.pricingVersion())
                .setParameter("estimatedCost", authorization.estimatedCost())
                .setParameter("reservationId", authorization.reservationId())
                .setParameter("authorizedAt", authorizedAt)
                .setParameter("sendBefore", request.sendBefore())
                .setParameter("permitRef", call.providerPermitRef())
                .setParameter("permitExpiresAt", call.providerPermitExpiresAt())
                .setParameter("inputRate", rates.input())
                .setParameter("outputRate", rates.output())
                .setParameter("cacheRate", rates.cacheHit())
                .executeUpdate();
        if (inserted == 0) {
            throw new ModelCallRejectedException(ModelCallRejectedException.Code.DUPLICATE_CALL, null);
        }
        return authorization;
    }

    private void verifyExecution(PreparedCall call) {
        if (call.taskId() == null) {
            return;
        }
        List<?> rows = entities.createNativeQuery("""
                SELECT execution_epoch, state, execution_deadline FROM public.model_task WHERE id = :taskId FOR UPDATE
                """).setParameter("taskId", call.taskId()).getResultList();
        if (rows.isEmpty()) {
            throw stale();
        }
        Object[] row = (Object[]) rows.getFirst();
        long epoch = ((Number) row[0]).longValue();
        String state = (String) row[1];
        Instant deadline = toInstant(row[2]);
        if (epoch != call.executionEpoch() || !isActive(state)
                || deadline == null || !call.startedAt().isBefore(deadline)) {
            throw stale();
        }
        if (call.itemId() != null) {
            Number count = (Number) entities.createNativeQuery("""
                    SELECT count(*) FROM public.model_task_item
                    WHERE id = :itemId AND task_id = :taskId
                      AND state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT')
                    """).setParameter("itemId", call.itemId()).setParameter("taskId", call.taskId())
                    .getSingleResult();
            if (count.longValue() == 0) {
                throw stale();
            }
        }
    }

    private static boolean isActive(String state) {
        return "QUEUED".equals(state) || "RUNNING".equals(state) || "RETRY_WAIT".equals(state);
    }

    private static ModelCallRejectedException stale() {
        return new ModelCallRejectedException(ModelCallRejectedException.Code.STALE_EXECUTION, null);
    }

    private boolean attemptExists(UUID callId) {
        Number count = (Number) entities.createNativeQuery("""
                SELECT count(*) FROM public.model_attempt WHERE call_id = :callId
                """).setParameter("callId", callId).getSingleResult();
        return count.longValue() > 0;
    }

    @Override
    @Transactional
    public boolean confirmDispatch(UUID callId, Instant now) {
        return entities.createNativeQuery("""
                UPDATE public.model_attempt a
                SET outbound_state = 'SENT', sent_at = :now,
                    lease_expires_at = a.provider_permit_expires_at
                WHERE a.call_id = :callId AND a.outbound_state = 'AUTHORIZED' AND a.outcome = 'PREPARED'
                  AND a.sent_at IS NULL AND a.ended_at IS NULL
                  AND (a.send_before IS NULL OR a.send_before > :now)
                  AND (a.provider_permit_expires_at IS NULL OR a.provider_permit_expires_at > :now)
                  AND (a.task_id IS NULL OR EXISTS (
                      SELECT 1 FROM public.model_task t
                      WHERE t.id = a.task_id AND t.execution_epoch = a.execution_epoch
                        AND t.state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT')
                        AND t.deadline > :now
                        AND (t.execution_deadline IS NULL OR t.execution_deadline > :now)))
                  AND (a.item_id IS NULL OR EXISTS (
                      SELECT 1 FROM public.model_task_item i
                      WHERE i.id = a.item_id AND i.task_id = a.task_id
                        AND i.state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT')))
                """).setParameter("now", now).setParameter("callId", callId).executeUpdate() > 0;
    }

    @Override
    @Transactional
    public boolean renew(UUID callId, Instant now, Instant until) {
        boolean renewed = entities.createNativeQuery("""
                UPDATE public.model_attempt a
                SET lease_expires_at = GREATEST(lease_expires_at, :until)
                WHERE call_id = :callId AND outbound_state = 'SENT' AND outcome = 'PREPARED'
                  AND ended_at IS NULL AND lease_expires_at > :now
                  AND (task_id IS NULL OR EXISTS (
                      SELECT 1 FROM public.model_task t
                      WHERE t.id = a.task_id AND t.execution_epoch = a.execution_epoch AND t.state = 'RUNNING'))
                """).setParameter("now", now).setParameter("until", until)
                .setParameter("callId", callId).executeUpdate() == 1;
        if (renewed) {
            entities.createNativeQuery("""
                    UPDATE public.model_task t
                    SET execution_deadline = GREATEST(t.execution_deadline, :until),
                        deadline = GREATEST(t.deadline, :until)
                    FROM public.model_attempt a
                    WHERE a.call_id = :callId AND a.purpose = 'QA_GENERATION'
                      AND t.id = a.task_id AND t.execution_epoch = a.execution_epoch AND t.state = 'RUNNING'
                    """).setParameter("until", until).setParameter("callId", callId).executeUpdate();
        }
        return renewed;
    }

    @Override
    @Transactional
    public boolean finishSettled(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.Settlement settlement) {
        return finishSettledInternal(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost, budget, settlement, null);
    }

    @Override
    @Transactional
    public boolean finishSettled(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.Settlement settlement, ModelCompletionReceipt completionReceipt) {
        return finishSettledInternal(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost, budget, settlement,
                completionReceipt);
    }

    private boolean finishSettledInternal(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt,
            Long latencyMs, Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.Settlement settlement, ModelCompletionReceipt completionReceipt) {
        requireSuccessfulReceipt(outcome, completionReceipt);
        boolean updated = finishRow(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost);
        if (!updated) {
            return false;
        }
        if (completionReceipt != null) {
            insertCompletionReceipt(completionReceipt);
        }
        if (settlement != null) {
            budget.settle(settlement);
        }
        return true;
    }

    @Override
    @Transactional
    public boolean finishReleased(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis) {
        return finishReleasedInternal(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost, budget, basis, null);
    }

    @Override
    @Transactional
    public boolean finishReleased(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis, ModelCompletionReceipt completionReceipt) {
        return finishReleasedInternal(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost, budget, basis, completionReceipt);
    }

    private boolean finishReleasedInternal(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt,
            Long latencyMs, Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis, ModelCompletionReceipt completionReceipt) {
        requireSuccessfulReceipt(outcome, completionReceipt);
        boolean updated = finishRow(callId, outcome, endedAt, latencyMs, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost);
        if (!updated) {
            return false;
        }
        if (completionReceipt != null) {
            insertCompletionReceipt(completionReceipt);
        }
        if (basis != null) {
            budget.release(callId, basis);
        }
        return true;
    }

    private static void requireSuccessfulReceipt(ModelUsagePort.Outcome outcome,
            ModelCompletionReceipt completionReceipt) {
        if (completionReceipt != null && outcome != ModelUsagePort.Outcome.SUCCEEDED) {
            throw new IllegalArgumentException("completion receipt requires a successful outcome");
        }
    }

    @Override
    @Transactional
    public boolean recordCompletionReceipt(ModelCompletionReceipt receipt) {
        Objects.requireNonNull(receipt, "completionReceipt");
        return insertCompletionReceipt(receipt);
    }

    private boolean insertCompletionReceipt(ModelCompletionReceipt receipt) {
        int inserted = entities.createNativeQuery("""
                INSERT INTO public.model_completion_receipt
                (task_id, generation_id, attempt_id, producer_execution_epoch, final_batch_no)
                VALUES (:taskId, :generationId, :attemptId, :producerExecutionEpoch, :finalBatchNo)
                ON CONFLICT (task_id) DO NOTHING
                """)
                .setParameter("taskId", receipt.taskId())
                .setParameter("generationId", receipt.generationId())
                .setParameter("attemptId", receipt.attemptId())
                .setParameter("producerExecutionEpoch", receipt.producerExecutionEpoch())
                .setParameter("finalBatchNo", receipt.finalBatchNo())
                .executeUpdate();
        if (inserted > 0) {
            return true;
        }
        ModelCompletionReceipt existing = findCompletionReceipt(receipt.taskId()).orElse(null);
        if (!receipt.equals(existing)) {
            throw new IllegalStateException("MODEL_COMPLETION_RECEIPT_CONFLICT");
        }
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ModelCompletionReceipt> findCompletionReceipt(UUID taskId) {
        Objects.requireNonNull(taskId, "taskId");
        List<?> rows = entities.createNativeQuery("""
                SELECT generation_id, task_id, attempt_id, producer_execution_epoch, final_batch_no
                FROM public.model_completion_receipt WHERE task_id = :taskId
                """).setParameter("taskId", taskId).getResultList();
        return rows.isEmpty() ? Optional.empty() : Optional.of(toReceipt((Object[]) rows.getFirst()));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ModelCompletionReceipt> findLatestCompletionReceipt(UUID generationId) {
        Objects.requireNonNull(generationId, "generationId");
        List<?> rows = entities.createNativeQuery("""
                SELECT generation_id, task_id, attempt_id, producer_execution_epoch, final_batch_no
                FROM public.model_completion_receipt WHERE generation_id = :generationId
                ORDER BY created_at DESC, task_id DESC LIMIT 1
                """).setParameter("generationId", generationId).getResultList();
        return rows.isEmpty() ? Optional.empty() : Optional.of(toReceipt((Object[]) rows.getFirst()));
    }

    private static ModelCompletionReceipt toReceipt(Object[] row) {
        return new ModelCompletionReceipt((UUID) row[0], (UUID) row[1], (UUID) row[2],
                ((Number) row[3]).longValue(), ((Number) row[4]).longValue());
    }

    private boolean finishRow(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost) {
        Long cache = tokensIn == null ? null : cacheHitInputTokens;
        boolean updated = entities.createNativeQuery("""
                UPDATE public.model_attempt
                SET outcome = :outcome, latency_ms = :latency, ended_at = :endedAt,
                    tokens_in = :tokensIn, tokens_out = :tokensOut, total_tokens = :totalTokens,
                    cache_hit_input_tokens = :cacheHit, provider_request_id = :requestId,
                    error_code = :errorCode, actual_cost = :actualCost
                WHERE call_id = :callId AND outcome = 'PREPARED' AND ended_at IS NULL
                  AND outbound_state = 'SENT' AND sent_at IS NOT NULL
                """)
                .setParameter("outcome", outcome.name())
                .setParameter("latency", latencyMs)
                .setParameter("endedAt", endedAt)
                .setParameter("tokensIn", tokensIn)
                .setParameter("tokensOut", tokensOut)
                .setParameter("totalTokens", totalTokens)
                .setParameter("cacheHit", cache)
                .setParameter("requestId", providerRequestId)
                .setParameter("errorCode", errorCode)
                .setParameter("actualCost", ModelCosting.normalizeCost(actualCost))
                .setParameter("callId", callId)
                .executeUpdate() > 0;
        if (updated) {
            finishTask(callId, endedAt, outcome == ModelUsagePort.Outcome.SUCCEEDED ? "SUCCEEDED" : "FAILED");
        }
        return updated;
    }

    private void finishTask(UUID callId, Instant endedAt, String terminal) {
        entities.createNativeQuery("""
                UPDATE public.model_task t SET state = :terminal, ended_at = :endedAt,
                    result_ref = CAST(a.call_id AS text)
                FROM public.model_attempt a WHERE a.call_id = :callId AND a.task_id = t.id
                    AND t.execution_epoch = a.execution_epoch AND t.state = 'RUNNING'
                """).setParameter("terminal", terminal).setParameter("endedAt", endedAt)
                .setParameter("callId", callId).executeUpdate();
        entities.createNativeQuery("""
                UPDATE public.model_task_item i SET state = :terminal, attempt_count = attempt_count + 1,
                    result_ref = CAST(a.call_id AS text), failure_code = a.error_code
                FROM public.model_attempt a JOIN public.model_task t ON t.id = a.task_id
                WHERE a.call_id = :callId AND a.item_id = i.id
                  AND t.execution_epoch = a.execution_epoch
                  AND i.state IN ('QUEUED', 'RUNNING', 'RETRY_WAIT')
                """).setParameter("terminal", terminal).setParameter("callId", callId).executeUpdate();
    }

    @Override
    @Transactional
    public void notSent(UUID callId, Instant endedAt, Long latencyMs, String errorCode, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis) {
        boolean updated = entities.createNativeQuery("""
                UPDATE public.model_attempt
                SET latency_ms = :latency, error_code = :errorCode, ended_at = :endedAt
                WHERE call_id = :callId AND outcome = 'PREPARED' AND sent_at IS NULL AND ended_at IS NULL
                  AND outbound_state <> 'SENT'
                """).setParameter("latency", latencyMs).setParameter("errorCode", errorCode)
                .setParameter("endedAt", endedAt).setParameter("callId", callId).executeUpdate() > 0;
        if (updated) {
            finishTask(callId, endedAt, "FAILED");
            if (basis != null) {
                budget.release(callId, basis);
            }
        }
    }

    @Override
    @Transactional
    public int recoverExpired(Instant now, Duration grace, ModelBudgetPort budget) {
        Instant cutoff = now.minus(grace);
        List<?> rows = entities.createNativeQuery("""
                SELECT call_id, sent_at, outbound_state FROM public.model_attempt
                WHERE purpose IN ('QA_QUERY', 'QA_RERANK', 'QA_GENERATION', 'QA_PLAN', 'QA_TITLE')
                  AND outbound_state IN ('AUTHORIZED', 'SENT') AND outcome = 'PREPARED'
                  AND ended_at IS NULL
                  AND (lease_expires_at <= :now OR (lease_expires_at IS NULL
                       AND COALESCE(send_before, authorized_at, started_at) < :cutoff))
                ORDER BY started_at, call_id LIMIT 100 FOR UPDATE SKIP LOCKED
                """).setParameter("cutoff", cutoff).setParameter("now", now).getResultList();
        int recovered = 0;
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            UUID callId = (UUID) row[0];
            boolean sent = row[1] != null || "SENT".equals(row[2]);
            int updated = entities.createNativeQuery("""
                    UPDATE public.model_attempt
                    SET outcome = 'UNKNOWN', ended_at = :now, error_code = :errorCode
                    WHERE call_id = :callId AND outcome = 'PREPARED' AND ended_at IS NULL
                    """).setParameter("now", now)
                    .setParameter("errorCode", sent ? "MODEL_RECOVERY_UNKNOWN" : "MODEL_RECOVERY_UNCONFIRMED")
                    .setParameter("callId", callId).executeUpdate();
            if (updated > 0) {
                finishTask(callId, now, "FAILED");
                recovered++;
                budget.release(callId, new ModelBudgetPort.ReleaseBasis(
                        ModelBudgetPort.ReleaseKind.RECOVERY_FAILURE,
                        sent ? "EXPIRED_EXECUTION" : "EXPIRED_UNCONFIRMED_SEND",
                        sent ? "MODEL_RECOVERY_UNKNOWN" : "MODEL_RECOVERY_UNCONFIRMED"));
            }
        }
        return recovered;
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        return null;
    }
}
