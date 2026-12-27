package io.github.iy88.project2.model;

import jakarta.persistence.EntityManager;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * Aggregates answer-scoped model attempts. Native SQL is used because model_attempt has no JPA
 * entity and the filtered aggregate relies on PostgreSQL FILTER and sent-outbound predicates;
 * this class owns the attempt table and never reads QA session or answer tables.
 */
public class JpaAnswerUsageReader implements AnswerUsageReader {
    private static final String GENERATION_ATTEMPT =
            "(operation = 'GENERATION' OR purpose IN ('QA_PLAN', 'QA_GENERATION'))";
    // Same sent-outbound rule as the usage projection: authorized-unsent rows are not sent calls.
    private static final String SENT = """
            (sent_at IS NOT NULL
             OR (outcome <> 'PREPARED'
                 AND error_code IS DISTINCT FROM 'EMBEDDING_RECOVERY_UNKNOWN'
                 AND error_code IS DISTINCT FROM 'MODEL_RECOVERY_UNCONFIRMED'
                 AND outbound_state <> 'AUTHORIZED'))
            """;
    private static final int COLUMN_COUNT = 14;
    private static final String AGGREGATE_SQL = """
            WITH answer_attempts AS (
                SELECT answer_version_id, outcome, ended_at, tokens_in, tokens_out, cache_hit_input_tokens,
                       %s AS generation_attempt, %s AS sent
                FROM public.model_attempt
                WHERE answer_version_id IN (:ids) AND purpose <> 'QA_TITLE'
            )
            SELECT
                count(*) FILTER (WHERE outcome = 'PREPARED' AND ended_at IS NULL) AS inflight_all,
                count(*) FILTER (WHERE outcome = 'PREPARED' AND ended_at IS NULL
                    AND generation_attempt) AS inflight_generation,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND sent) AS measured_all,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND sent AND tokens_in IS NOT NULL)
                    AS input_known,
                COALESCE(SUM(tokens_in) FILTER (
                    WHERE outcome <> 'PREPARED' AND sent AND tokens_in IS NOT NULL), 0)::bigint
                    AS input_sum,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND sent
                    AND generation_attempt) AS measured_generation,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND sent
                    AND generation_attempt AND tokens_out IS NOT NULL) AS output_known,
                COALESCE(SUM(tokens_out) FILTER (WHERE outcome <> 'PREPARED' AND sent
                    AND generation_attempt AND tokens_out IS NOT NULL), 0)::bigint AS output_sum,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND sent
                    AND generation_attempt AND cache_hit_input_tokens IS NOT NULL) AS cache_known,
                COALESCE(SUM(cache_hit_input_tokens) FILTER (WHERE outcome <> 'PREPARED' AND sent
                    AND generation_attempt AND cache_hit_input_tokens IS NOT NULL), 0)::bigint AS cache_sum,
                count(*) FILTER (WHERE outcome = 'PREPARED' AND ended_at IS NOT NULL AND NOT sent)
                    AS no_send_terminal,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND NOT sent) AS uncertain_unsent,
                count(*) FILTER (WHERE generation_attempt AND outcome = 'PREPARED'
                    AND ended_at IS NOT NULL AND NOT sent) AS generation_no_send_terminal,
                count(*) FILTER (WHERE generation_attempt AND outcome <> 'PREPARED' AND NOT sent)
                    AS generation_uncertain_unsent, answer_version_id
            FROM answer_attempts GROUP BY answer_version_id
            """.formatted(GENERATION_ATTEMPT, SENT);

    private final EntityManager entities;

    public JpaAnswerUsageReader(EntityManager entities) {
        this.entities = Objects.requireNonNull(entities, "entities");
    }

    @Override
    @Transactional(readOnly = true)
    public AnswerUsage read(UUID answerVersionId) {
        if (answerVersionId == null) {
            return AnswerUsage.unknown();
        }
        return readByAnswers(List.of(answerVersionId)).get(answerVersionId);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, AnswerUsage> readByAnswers(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, AnswerUsage> result = new HashMap<>();
        // The single-answer aggregate returned all zero counts for an answer with no attempts.
        ids.forEach(id -> result.put(id, AnswerUsage.pending()));
        List<?> rows = entities.createNativeQuery(AGGREGATE_SQL).setParameter("ids", ids).getResultList();
        for (Object raw : rows) {
            if (!(raw instanceof Object[] columns) || columns.length != COLUMN_COUNT + 1
                    || !(columns[COLUMN_COUNT] instanceof UUID id) || !result.containsKey(id)) {
                throw new IllegalStateException("Answer usage aggregation returned an unexpected row");
            }
            result.put(id, aggregate(columns));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public GenerationReceipt generationReceipt(UUID answerVersionId) {
        java.util.List<?> results = entities.createNativeQuery("""
                SELECT a.call_id, a.total_tokens, a.reasoning_tokens
                FROM public.model_attempt a
                JOIN public.model_completion_receipt r ON r.task_id = a.task_id
                WHERE a.answer_version_id = :answerVersionId AND a.operation = 'GENERATION'
                  AND a.purpose = 'QA_GENERATION' AND a.outcome = 'SUCCEEDED' AND a.sent_at IS NOT NULL
                """).setParameter("answerVersionId", answerVersionId).getResultList();
        if (results.size() != 1) {
            return null;
        }
        Object[] row = (Object[]) results.getFirst();
        return new GenerationReceipt((UUID) row[0], (Long) row[1], (Long) row[2]);
    }

    private static AnswerUsage aggregate(Object[] columns) {
        long inflightAll = count(columns[0]);
        long inflightGeneration = count(columns[1]);
        long measuredAll = count(columns[2]);
        long inputKnown = count(columns[3]);
        long inputSum = count(columns[4]);
        long measuredGeneration = count(columns[5]);
        long outputKnown = count(columns[6]);
        long outputSum = count(columns[7]);
        long cacheKnown = count(columns[8]);
        long cacheSum = count(columns[9]);
        long noSendTerminal = count(columns[10]);
        long uncertainUnsent = count(columns[11]);
        long generationNoSendTerminal = count(columns[12]);
        long generationUncertainUnsent = count(columns[13]);

        AnswerUsage.FieldStatus inputStatus = status(measuredAll, inputKnown, inflightAll,
                noSendTerminal, uncertainUnsent);
        boolean hasGenerationAttempts = measuredGeneration > 0 || inflightGeneration > 0
                || generationNoSendTerminal > 0 || generationUncertainUnsent > 0;
        // Before a generation attempt exists, retain the unanswered/no-send usage states.
        AnswerUsage.FieldStatus cacheStatus = hasGenerationAttempts
                ? status(measuredGeneration, cacheKnown, inflightGeneration, generationNoSendTerminal,
                        generationUncertainUnsent)
                : status(measuredAll, 0, inflightAll, noSendTerminal, uncertainUnsent);
        AnswerUsage.FieldStatus outputStatus;
        if (measuredGeneration > 0) {
            outputStatus = status(measuredGeneration, outputKnown, inflightGeneration, noSendTerminal,
                    uncertainUnsent);
        } else if (inflightGeneration > 0 || inflightAll > 0) {
            outputStatus = AnswerUsage.FieldStatus.PENDING;
        } else if (uncertainUnsent > 0 || measuredAll > 0 || noSendTerminal > 0) {
            outputStatus = AnswerUsage.FieldStatus.UNKNOWN;
        } else {
            outputStatus = AnswerUsage.FieldStatus.PENDING;
        }
        return new AnswerUsage(value(inputStatus, inputSum), value(outputStatus, outputSum),
                value(cacheStatus, cacheSum), inputStatus, outputStatus, cacheStatus);
    }

    private static AnswerUsage.FieldStatus status(long measured, long known, long inflight,
            long noSendTerminal, long uncertainUnsent) {
        if (measured > 0) {
            if (known == 0) {
                return AnswerUsage.FieldStatus.UNKNOWN;
            }
            return known < measured || inflight > 0 || uncertainUnsent > 0
                    ? AnswerUsage.FieldStatus.PARTIAL : AnswerUsage.FieldStatus.KNOWN;
        }
        if (inflight > 0) {
            return AnswerUsage.FieldStatus.PENDING;
        }
        if (uncertainUnsent > 0 || noSendTerminal > 0) {
            return AnswerUsage.FieldStatus.UNKNOWN;
        }
        return AnswerUsage.FieldStatus.PENDING;
    }

    private static Long value(AnswerUsage.FieldStatus status, long sum) {
        return status == AnswerUsage.FieldStatus.KNOWN || status == AnswerUsage.FieldStatus.PARTIAL
                ? sum : null;
    }

    private static long count(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw new IllegalStateException("Answer usage aggregation returned a non-numeric value");
    }
}
