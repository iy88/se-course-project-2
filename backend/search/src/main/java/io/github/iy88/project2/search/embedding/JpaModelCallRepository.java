package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/** JPA owns normal model-call persistence; only ordering and the one-time insert are explicit. */
public class JpaModelCallRepository implements ModelCallRepository {
    private static final String ORDER = " ORDER BY call.startedAt DESC, call.callId DESC";

    // A call is sent only after the one-time SENT confirmation. Legacy I02 terminal rows without
    // sent_at stay compatible, while recovered unconfirmed rows remain unsent.
    private static final String SENT = """
            (sent_at IS NOT NULL
             OR (outcome <> 'PREPARED'
                 AND error_code IS DISTINCT FROM 'EMBEDDING_RECOVERY_UNKNOWN'
                 AND error_code IS DISTINCT FROM 'MODEL_RECOVERY_UNCONFIRMED'
                 AND outbound_state <> 'AUTHORIZED'))
            """;

    // Aggregation stays in PostgreSQL so large windows never materialize in the application; JPQL
    // cannot express the Asia/Shanghai timezone conversion used for daily buckets.
    private static final String AGGREGATES = """
            count(*) FILTER (WHERE outcome = 'PREPARED') AS prepared_count,
            count(*) FILTER (WHERE %s) AS sent_count,
            count(*) FILTER (WHERE outcome = 'SUCCEEDED') AS succeeded_count,
            count(*) FILTER (WHERE outcome = 'FAILED') AS failed_count,
            count(*) FILTER (WHERE outcome = 'UNKNOWN') AS unknown_outcome_count,
            count(*) FILTER (WHERE %s AND retry_of_call_id IS NOT NULL) AS retry_count,
            COALESCE(SUM(COALESCE(tokens_in, 0))
                FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint AS tokens_in,
            COALESCE(SUM(COALESCE(tokens_out, 0))
                FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint AS tokens_out,
            COALESCE(SUM(COALESCE(total_tokens, 0))
                FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint AS total_tokens,
            count(*) FILTER (WHERE outcome <> 'PREPARED' AND total_tokens IS NULL) AS unknown_usage_count,
            COALESCE(SUM(COALESCE(cache_hit_input_tokens, 0))
                FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint AS cache_hit_input_tokens,
            count(*) FILTER (WHERE authorized_at IS NOT NULL AND NOT %s) AS authorized_unsent_count
            """.formatted(SENT, SENT, SENT);

    private final EntityManager entities;

    public JpaModelCallRepository(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    @Transactional
    public void prepare(ModelCall call) {
        entities.persist(ModelCallEntity.prepared(call));
        // Flush makes a duplicate one-time call ID fail before the transport is contacted.
        entities.flush();
    }

    @Override
    @Transactional
    public ModelBudgetPort.Authorization prepareAuthorized(ModelCall call,
            ModelBudgetPort.AuthorizationRequest request, ModelBudgetPort budget) {
        ModelBudgetPort.Decision decision = budget.authorize(request);
        if (!(decision instanceof ModelBudgetPort.Authorized authorized)) {
            throw new ModelBudgetDeniedException(decision);
        }
        ModelBudgetPort.Authorization authorization = authorized.authorization();
        var entity = ModelCallEntity.prepared(call);
        Instant authorizedAt = authorization.authorizedAt() == null ? call.startedAt()
                : authorization.authorizedAt();
        Instant sendBefore = request.sendBefore() == null ? authorization.sendBefore() : request.sendBefore();
        entity.authorize(authorization, sendBefore, authorizedAt, request.providerPermitRef(),
                request.providerPermitExpiresAt());
        entities.persist(entity);
        entities.flush();
        return authorization;
    }

    @Override
    @Transactional
    public void confirmSent(UUID callId, Instant sentAt) {
        int updated = entities.createNativeQuery("""
                UPDATE public.model_attempt
                SET outbound_state = 'SENT', sent_at = :sentAt
                WHERE call_id = :callId AND outcome = 'PREPARED' AND sent_at IS NULL AND ended_at IS NULL
                  AND outbound_state IN ('PREPARED', 'AUTHORIZED')
                  AND (send_before IS NULL OR send_before > :sentAt)
                  AND (provider_permit_expires_at IS NULL OR provider_permit_expires_at > :sentAt)
                """).setParameter("sentAt", sentAt).setParameter("callId", callId).executeUpdate();
        if (updated == 0) {
            throw new IllegalStateException("Model call dispatch was not confirmed");
        }
    }

    @Override
    @Transactional
    public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode) {
        finishRow(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens, null,
                providerRequestId, errorCode, null, false);
    }

    @Override
    @Transactional
    public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode, BigDecimal actualCost) {
        finishRow(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens, null,
                providerRequestId, errorCode, actualCost, true);
    }

    @Override
    @Transactional
    public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost) {
        finishRow(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens,
                cacheHitInputTokens, providerRequestId, errorCode, actualCost, true);
    }

    @Override
    @Transactional
    public void finishSettled(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.Settlement settlement) {
        if (finishRow(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens, null,
                providerRequestId, errorCode, actualCost, true) && settlement != null) {
            budget.settle(settlement);
        }
    }

    @Override
    @Transactional
    public void finishReleased(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
            String errorCode, BigDecimal actualCost, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis) {
        if (finishRow(callId, outcome, finishedAt, latencyMs, dimensions, tokensIn, tokensOut, totalTokens, null,
                providerRequestId, errorCode, actualCost, true) && basis != null) {
            budget.release(callId, basis);
        }
    }

    private boolean finishRow(UUID callId, ModelUsagePort.Outcome outcome, Instant endedAt, Long latencyMs,
            Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, Long cacheHitInputTokens,
            String providerRequestId, String errorCode, BigDecimal actualCost, boolean updateActualCost) {
        String actualCostClause = updateActualCost ? ", call.actualCost = :actualCost" : "";
        Long cacheHit = tokensIn == null ? null : cacheHitInputTokens;
        var query = entities.createQuery("""
                UPDATE ModelCallEntity call
                SET call.outcome = :outcome, call.latencyMs = :latency, call.dimensions = :dimensions,
                    call.tokensIn = :tokensIn, call.tokensOut = :tokensOut, call.totalTokens = :totalTokens,
                    call.cacheHitInputTokens = :cacheHit, call.endedAt = COALESCE(call.endedAt, :endedAt),
                    call.providerRequestId = :requestId, call.errorCode = :errorCode,
                    call.outboundState = 'SENT', call.sentAt = COALESCE(call.sentAt, :endedAt)"""
                + actualCostClause + """

                WHERE call.callId = :callId AND call.outcome = :prepared
                """);
        query.setParameter("outcome", outcome).setParameter("latency", latencyMs)
                .setParameter("dimensions", dimensions).setParameter("tokensIn", tokensIn)
                .setParameter("tokensOut", tokensOut).setParameter("totalTokens", totalTokens)
                .setParameter("cacheHit", cacheHit).setParameter("endedAt", endedAt)
                .setParameter("requestId", providerRequestId).setParameter("errorCode", errorCode)
                .setParameter("callId", callId).setParameter("prepared", ModelUsagePort.Outcome.PREPARED);
        if (updateActualCost) {
            query.setParameter("actualCost", actualCost);
        }
        return query.executeUpdate() > 0;
    }

    @Override
    @Transactional
    public void recoverExpiredReservations(ModelBudgetPort budget) {
        // Only I02 embedding attempts owned by this reservation flow are recovered. QA task/attempt
        // rows share model_attempt but have their own execution, ownership and recovery path.
        List<?> abandoned = entities.createNativeQuery("""
                SELECT call_id, sent_at, outbound_state FROM public.model_attempt
                WHERE operation = 'EMBEDDING'
                  AND purpose IN ('SEARCH_QUERY', 'COURSE_INDEX', 'MATERIAL_INDEX')
                  AND task_id IS NULL
                  AND budget_reservation_id IS NOT NULL
                  AND outcome = 'PREPARED' AND error_code IS NULL AND ended_at IS NULL
                  AND send_before IS NOT NULL
                  AND send_before < clock_timestamp() - INTERVAL '60 seconds'
                ORDER BY send_before, call_id LIMIT 100 FOR UPDATE SKIP LOCKED
                """).getResultList();
        for (Object raw : abandoned) {
            Object[] row = (Object[]) raw;
            UUID callId = (UUID) row[0];
            boolean sent = row[1] != null || "SENT".equals(row[2]);
            String errorCode = sent ? "MODEL_RECOVERY_UNKNOWN" : "EMBEDDING_RECOVERY_UNKNOWN";
            String update = sent ? """
                    UPDATE public.model_attempt
                    SET outcome = 'UNKNOWN', error_code = :errorCode, ended_at = clock_timestamp()
                    WHERE call_id = :callId AND outcome = 'PREPARED' AND ended_at IS NULL
                    """ : """
                    UPDATE public.model_attempt
                    SET outcome = 'UNKNOWN', error_code = :errorCode, ended_at = clock_timestamp(),
                        outbound_state = 'AUTHORIZED', sent_at = NULL
                    WHERE call_id = :callId AND outcome = 'PREPARED' AND ended_at IS NULL
                    """;
            int updated = entities.createNativeQuery(update).setParameter("errorCode", errorCode)
                    .setParameter("callId", callId).executeUpdate();
            if (updated > 0) {
                budget.release(callId, new ModelBudgetPort.ReleaseBasis(
                        ModelBudgetPort.ReleaseKind.RECOVERY_FAILURE, "EXPIRED_EXECUTION", errorCode));
            }
        }
    }

    @Override
    @Transactional
    public void notSent(UUID callId, Long latencyMs, String errorCode) {
        applyNotSent(callId, null, latencyMs, errorCode);
    }

    @Override
    @Transactional
    public void notSent(UUID callId, Instant endedAt, Long latencyMs, String errorCode) {
        applyNotSent(callId, endedAt, latencyMs, errorCode);
    }

    @Override
    @Transactional
    public void notSentWithRelease(UUID callId, Long latencyMs, String errorCode, ModelBudgetPort budget,
            ModelBudgetPort.ReleaseBasis basis) {
        if (applyNotSent(callId, null, latencyMs, errorCode) && basis != null) {
            budget.release(callId, basis);
        }
    }

    @Override
    @Transactional
    public void notSentWithRelease(UUID callId, Instant endedAt, Long latencyMs, String errorCode,
            ModelBudgetPort budget, ModelBudgetPort.ReleaseBasis basis) {
        if (applyNotSent(callId, endedAt, latencyMs, errorCode) && basis != null) {
            budget.release(callId, basis);
        }
    }

    private boolean applyNotSent(UUID callId, Instant endedAt, Long latencyMs, String errorCode) {
        String endedClause = endedAt == null ? "call.endedAt = COALESCE(call.endedAt, call.startedAt)"
                : "call.endedAt = COALESCE(call.endedAt, :endedAt)";
        var query = entities.createQuery("""
                UPDATE ModelCallEntity call
                SET call.latencyMs = :latency, call.errorCode = :errorCode,
                    call.outboundState = CASE WHEN call.outboundState = 'SENT' THEN 'AUTHORIZED'
                        ELSE call.outboundState END,
                    call.sentAt = NULL, """ + endedClause + """
                WHERE call.callId = :callId AND call.outcome = :prepared
                """).setParameter("latency", latencyMs).setParameter("errorCode", errorCode)
                .setParameter("callId", callId).setParameter("prepared", ModelUsagePort.Outcome.PREPARED);
        if (endedAt != null) {
            query.setParameter("endedAt", endedAt);
        }
        return query.executeUpdate() > 0;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit) {
        var query = entities.createQuery(select(filter) + ORDER, ModelCallEntity.class);
        bindJpql(query, filter);
        return query.setFirstResult(offset).setMaxResults(limit).getResultList().stream()
                .map(ModelCallEntity::toCall).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long count(ModelUsagePort.Filter filter) {
        StringBuilder jpql = new StringBuilder("SELECT count(call) FROM ModelCallEntity call WHERE "
                + "call.startedAt >= :from AND call.startedAt < :to");
        appendFilters(jpql, "call.", filter);
        var query = entities.createQuery(jpql.toString(), Long.class);
        bindJpql(query, filter);
        return query.getSingleResult();
    }

    @Override
    @Transactional(readOnly = true)
    public ModelUsagePort.UsageTotals totals(ModelUsagePort.Filter filter) {
        Query query = entities.createNativeQuery(
                "SELECT " + AGGREGATES + " FROM public.model_attempt WHERE " + where(filter));
        bindNative(query, filter);
        return usageTotals((Object[]) query.getSingleResult(), 0);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ModelUsagePort.ModelTotals> byModel(ModelUsagePort.Filter filter) {
        Query query = entities.createNativeQuery("SELECT provider, model, " + AGGREGATES
                + " FROM public.model_attempt WHERE " + where(filter)
                + " GROUP BY provider, model ORDER BY provider, model");
        bindNative(query, filter);
        List<ModelUsagePort.ModelTotals> groups = new ArrayList<>();
        List<?> rows = query.getResultList();
        for (Object row : rows) {
            Object[] columns = (Object[]) row;
            groups.add(new ModelUsagePort.ModelTotals((String) columns[0], (String) columns[1],
                    usageTotals(columns, 2)));
        }
        return List.copyOf(groups);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ModelUsagePort.DailyBucket> daily(ModelUsagePort.Filter filter) {
        String sql = """
                WITH filtered AS (
                    SELECT
                        date_trunc('day', started_at AT TIME ZONE 'Asia/Shanghai') AS local_day,
                        started_at, outcome, error_code, retry_of_call_id, tokens_in, tokens_out, total_tokens,
                        cache_hit_input_tokens, authorized_at, sent_at, outbound_state
                    FROM public.model_attempt
                    WHERE %s
                )
                SELECT
                    GREATEST(local_day AT TIME ZONE 'Asia/Shanghai', :from) AS bucket_from,
                    LEAST((local_day + interval '1 day') AT TIME ZONE 'Asia/Shanghai', :to) AS bucket_to,
                    %s
                FROM filtered
                GROUP BY local_day
                ORDER BY local_day
                """.formatted(where(filter), AGGREGATES);
        Query query = entities.createNativeQuery(sql);
        bindNative(query, filter);
        List<ModelUsagePort.DailyBucket> buckets = new ArrayList<>();
        List<?> rows = query.getResultList();
        for (Object row : rows) {
            Object[] columns = (Object[]) row;
            buckets.add(new ModelUsagePort.DailyBucket(instant(columns[0]), instant(columns[1]),
                    usageTotals(columns, 2)));
        }
        return List.copyOf(buckets);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ModelCall> lastSentCall(String requestKey) {
        return entities.createQuery("""
                SELECT call FROM ModelCallEntity call
                WHERE call.requestKey = :requestKey
                  AND (call.sentAt IS NOT NULL
                       OR (call.outcome <> :prepared
                           AND (call.errorCode IS NULL OR (call.errorCode <> :embeddingRecovery
                                AND call.errorCode <> :modelRecovery))
                           AND (call.outboundState IS NULL OR call.outboundState <> :authorized)))
                ORDER BY call.startedAt DESC, call.callId DESC
                """, ModelCallEntity.class).setParameter("requestKey", requestKey)
                .setParameter("prepared", ModelUsagePort.Outcome.PREPARED)
                .setParameter("embeddingRecovery", "EMBEDDING_RECOVERY_UNKNOWN")
                .setParameter("modelRecovery", "MODEL_RECOVERY_UNCONFIRMED")
                .setParameter("authorized", "AUTHORIZED").setMaxResults(1).getResultList()
                .stream().findFirst().map(ModelCallEntity::toCall);
    }

    @Override
    @Transactional(readOnly = true)
    public Instant asOf() {
        Object value = entities.createQuery("SELECT CURRENT_TIMESTAMP").getSingleResult();
        return instant(value);
    }

    private static String select(ModelUsagePort.Filter filter) {
        StringBuilder jpql = new StringBuilder("SELECT call FROM ModelCallEntity call WHERE "
                + "call.startedAt >= :from AND call.startedAt < :to");
        appendFilters(jpql, "call.", filter);
        return jpql.toString();
    }

    private static String where(ModelUsagePort.Filter filter) {
        StringBuilder sql = new StringBuilder("started_at >= :from AND started_at < :to");
        appendFilters(sql, "", filter);
        return sql.toString();
    }

    private static void appendFilters(StringBuilder sql, String alias, ModelUsagePort.Filter filter) {
        if (filter.provider() != null && !filter.provider().isBlank()) {
            sql.append(" AND ").append(alias).append("provider = :provider");
        }
        if (filter.model() != null && !filter.model().isBlank()) {
            sql.append(" AND ").append(alias).append("model = :model");
        }
        if (filter.purpose() != null) {
            sql.append(" AND ").append(alias).append("purpose = :purpose");
        }
        if (filter.outcome() != null) {
            sql.append(" AND ").append(alias).append("outcome = :outcome");
        }
    }

    private static void bindJpql(jakarta.persistence.TypedQuery<?> query, ModelUsagePort.Filter filter) {
        query.setParameter("from", filter.from()).setParameter("to", filter.to());
        if (filter.provider() != null && !filter.provider().isBlank()) {
            query.setParameter("provider", filter.provider());
        }
        if (filter.model() != null && !filter.model().isBlank()) {
            query.setParameter("model", filter.model());
        }
        if (filter.purpose() != null) {
            query.setParameter("purpose", filter.purpose());
        }
        if (filter.outcome() != null) {
            query.setParameter("outcome", filter.outcome());
        }
    }

    private static void bindNative(Query query, ModelUsagePort.Filter filter) {
        query.setParameter("from", filter.from()).setParameter("to", filter.to());
        if (filter.provider() != null && !filter.provider().isBlank()) {
            query.setParameter("provider", filter.provider());
        }
        if (filter.model() != null && !filter.model().isBlank()) {
            query.setParameter("model", filter.model());
        }
        if (filter.purpose() != null) {
            query.setParameter("purpose", filter.purpose().name());
        }
        if (filter.outcome() != null) {
            query.setParameter("outcome", filter.outcome().name());
        }
    }

    private static ModelUsagePort.UsageTotals usageTotals(Object[] columns, int offset) {
        return new ModelUsagePort.UsageTotals(number(columns[offset]), number(columns[offset + 1]),
                number(columns[offset + 2]), number(columns[offset + 3]), number(columns[offset + 4]),
                number(columns[offset + 5]), number(columns[offset + 6]), number(columns[offset + 7]),
                number(columns[offset + 8]), number(columns[offset + 9]), number(columns[offset + 10]),
                number(columns[offset + 11]));
    }

    private static long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw new IllegalStateException("Expected numeric model usage aggregate");
    }

    private static Instant instant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        throw new IllegalStateException("Expected timestamp bucket boundary");
    }
}
