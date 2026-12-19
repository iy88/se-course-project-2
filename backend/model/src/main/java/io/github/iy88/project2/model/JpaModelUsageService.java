package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Model-owned usage reader/writer projection over model_attempt, including QA facts. */
public final class JpaModelUsageService implements ModelUsagePort, ModelUsagePort.DailyAnalytics {
    // A call is sent only after the one-time SENT confirmation. I02 embedding rows written after
    // V72 keep their legacy terminal outcome without sent_at, so preserve that compatible path.
    private static final String SENT = """
            (sent_at IS NOT NULL
             OR (outcome <> 'PREPARED'
                 AND error_code IS DISTINCT FROM 'EMBEDDING_RECOVERY_UNKNOWN'
                 AND error_code IS DISTINCT FROM 'MODEL_RECOVERY_UNCONFIRMED'
                 AND outbound_state <> 'AUTHORIZED'))
            """;

    private static final String AGGREGATES = """
            count(*) FILTER (WHERE outcome = 'PREPARED') AS prepared_count,
            count(*) FILTER (WHERE %s) AS sent_count,
            count(*) FILTER (WHERE outcome = 'SUCCEEDED') AS succeeded_count,
            count(*) FILTER (WHERE outcome = 'FAILED') AS failed_count,
            count(*) FILTER (WHERE outcome = 'UNKNOWN') AS unknown_outcome_count,
            count(*) FILTER (WHERE %s AND retry_of_call_id IS NOT NULL) AS retry_count,
            COALESCE(SUM(COALESCE(tokens_in, 0)) FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint AS tokens_in,
            COALESCE(SUM(COALESCE(tokens_out, 0)) FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint AS tokens_out,
            COALESCE(SUM(COALESCE(total_tokens, 0)) FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint AS total_tokens,
            count(*) FILTER (WHERE %s AND total_tokens IS NULL) AS unknown_usage_count,
            COALESCE(SUM(COALESCE(cache_hit_input_tokens, 0)) FILTER (WHERE outcome <> 'PREPARED'), 0)::bigint
                AS cache_hit_input_tokens,
            count(*) FILTER (WHERE authorized_at IS NOT NULL AND NOT %s) AS authorized_unsent_count
            """.formatted(SENT, SENT, SENT, SENT);

    private final EntityManager entities;

    public JpaModelUsageService(EntityManager entities) {
        this.entities = Objects.requireNonNull(entities);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AttemptPage read(Filter filter, int page, int size) {
        validate(filter);
        if (page < 1 || size < 1) {
            throw new IllegalArgumentException("Usage page and size must be positive");
        }
        long offset = (page - 1L) * size;
        if (offset > ModelUsagePort.MAX_PAGE_OFFSET) {
            throw new IllegalArgumentException("Usage page offset exceeds the bound");
        }
        Query rowsQuery = entities.createNativeQuery("""
                SELECT call_id, provider, model, operation, purpose, started_at, outcome, latency_ms,
                       input_count, dimensions, tokens_in, tokens_out, total_tokens, provider_request_id,
                       error_code, retry_of_call_id, cache_hit_input_tokens,
                       CASE WHEN %s THEN COALESCE(sent_at, started_at) ELSE NULL END AS effective_sent_at,
                       ended_at
                FROM public.model_attempt WHERE %s
                ORDER BY started_at DESC, call_id DESC
                """.formatted(SENT, where(filter)));
        bindNative(rowsQuery, filter);
        rowsQuery.setFirstResult(Math.toIntExact(offset)).setMaxResults(size);
        List<Attempt> rows = new ArrayList<>();
        for (Object raw : rowsQuery.getResultList()) {
            rows.add(attempt((Object[]) raw));
        }
        Query countQuery = entities.createNativeQuery(
                "SELECT count(*) FROM public.model_attempt WHERE " + where(filter));
        bindNative(countQuery, filter);
        long total = ((Number) countQuery.getSingleResult()).longValue();
        long nextOffset = offset + size;
        boolean hasNext = nextOffset < total && nextOffset <= ModelUsagePort.MAX_PAGE_OFFSET;
        return new AttemptPage(List.copyOf(rows), total, hasNext, asOf());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Summary summarize(Filter filter) {
        validate(filter);
        return new Summary(asOf(), totals(filter), byModel(filter));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SummaryWithDaily summarizeWithDaily(Filter filter) {
        validate(filter);
        if (Duration.between(filter.from(), filter.to()).compareTo(ModelUsagePort.MAX_DAILY_WINDOW) > 0) {
            throw new IllegalArgumentException("Daily usage window exceeds the bound");
        }
        return new SummaryWithDaily(new Summary(asOf(), totals(filter), byModel(filter)), daily(filter));
    }

    private UsageTotals totals(Filter filter) {
        Query query = entities.createNativeQuery(
                "SELECT " + AGGREGATES + " FROM public.model_attempt WHERE " + where(filter));
        bindNative(query, filter);
        return usageTotals((Object[]) query.getSingleResult(), 0);
    }

    private List<ModelTotals> byModel(Filter filter) {
        Query query = entities.createNativeQuery("SELECT provider, model, " + AGGREGATES
                + " FROM public.model_attempt WHERE " + where(filter)
                + " GROUP BY provider, model ORDER BY provider, model");
        bindNative(query, filter);
        List<ModelTotals> groups = new ArrayList<>();
        for (Object raw : query.getResultList()) {
            Object[] columns = (Object[]) raw;
            groups.add(new ModelTotals((String) columns[0], (String) columns[1], usageTotals(columns, 2)));
        }
        return List.copyOf(groups);
    }

    private List<DailyBucket> daily(Filter filter) {
        String sql = """
                WITH filtered AS (
                    SELECT date_trunc('day', started_at AT TIME ZONE 'Asia/Shanghai') AS local_day,
                           started_at, outcome, error_code, retry_of_call_id, tokens_in, tokens_out,
                           total_tokens, cache_hit_input_tokens, authorized_at, sent_at, outbound_state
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
        List<DailyBucket> buckets = new ArrayList<>();
        for (Object raw : query.getResultList()) {
            Object[] columns = (Object[]) raw;
            buckets.add(new DailyBucket(instant(columns[0]), instant(columns[1]), usageTotals(columns, 2)));
        }
        return List.copyOf(buckets);
    }

    @Transactional(readOnly = true)
    public Instant asOf() {
        return instant(entities.createQuery("SELECT CURRENT_TIMESTAMP").getSingleResult());
    }

    private static void validate(Filter filter) {
        Objects.requireNonNull(filter, "Usage filter is required");
        if (filter.from() == null || filter.to() == null) {
            throw new IllegalArgumentException("Usage filter bounds are required");
        }
    }

    private static String where(Filter filter) {
        StringBuilder sql = new StringBuilder("started_at >= :from AND started_at < :to");
        if (notBlank(filter.provider())) {
            sql.append(" AND provider = :provider");
        }
        if (notBlank(filter.model())) {
            sql.append(" AND model = :model");
        }
        if (filter.purpose() != null) {
            sql.append(" AND purpose = :purpose");
        }
        if (filter.outcome() != null) {
            sql.append(" AND outcome = :outcome");
        }
        return sql.toString();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static void bindNative(Query query, Filter filter) {
        query.setParameter("from", filter.from()).setParameter("to", filter.to());
        if (notBlank(filter.provider())) {
            query.setParameter("provider", filter.provider());
        }
        if (notBlank(filter.model())) {
            query.setParameter("model", filter.model());
        }
        if (filter.purpose() != null) {
            query.setParameter("purpose", filter.purpose().name());
        }
        if (filter.outcome() != null) {
            query.setParameter("outcome", filter.outcome().name());
        }
    }

    private static Attempt attempt(Object[] row) {
        return new Attempt((UUID) row[0], (String) row[1], (String) row[2],
                ModelUsagePort.Operation.valueOf((String) row[3]),
                ModelUsagePort.Purpose.valueOf((String) row[4]), instant(row[5]),
                ModelUsagePort.Outcome.valueOf((String) row[6]), numberNullable(row[7]),
                integerNullable(row[8]), integerNullable(row[9]), numberNullable(row[10]),
                numberNullable(row[11]), numberNullable(row[12]), (String) row[13], (String) row[14],
                (UUID) row[15], numberNullable(row[16]), instantNullable(row[17]), instantNullable(row[18]));
    }

    private static UsageTotals usageTotals(Object[] columns, int offset) {
        return new UsageTotals(number(columns[offset]), number(columns[offset + 1]),
                number(columns[offset + 2]), number(columns[offset + 3]), number(columns[offset + 4]),
                number(columns[offset + 5]), number(columns[offset + 6]), number(columns[offset + 7]),
                number(columns[offset + 8]), number(columns[offset + 9]), number(columns[offset + 10]),
                number(columns[offset + 11]));
    }

    private static long number(Object value) {
        return ((Number) value).longValue();
    }

    private static Long numberNullable(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private static Integer integerNullable(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private static Instant instant(Object value) {
        Instant result = instantNullable(value);
        if (result == null) {
            throw new IllegalStateException("Expected timestamp value");
        }
        return result;
    }

    private static Instant instantNullable(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        throw new IllegalStateException("Expected timestamp value");
    }
}
