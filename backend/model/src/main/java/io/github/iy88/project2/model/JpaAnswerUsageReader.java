package io.github.iy88.project2.model;

import jakarta.persistence.EntityManager;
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
    private static final int COLUMN_COUNT = 12;
    private static final String AGGREGATE_SQL = """
            SELECT
                count(*) FILTER (WHERE outcome = 'PREPARED' AND ended_at IS NULL) AS inflight_all,
                count(*) FILTER (WHERE outcome = 'PREPARED' AND ended_at IS NULL
                    AND %s) AS inflight_output,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND %s) AS measured_all,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND %s AND tokens_in IS NOT NULL)
                    AS input_known,
                COALESCE(SUM(tokens_in) FILTER (
                    WHERE outcome <> 'PREPARED' AND %s AND tokens_in IS NOT NULL), 0)::bigint
                    AS input_sum,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND %s
                    AND %s) AS output_measured,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND %s
                    AND %s AND tokens_out IS NOT NULL) AS output_known,
                COALESCE(SUM(tokens_out) FILTER (WHERE outcome <> 'PREPARED' AND %s
                    AND %s AND tokens_out IS NOT NULL), 0)::bigint AS output_sum,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND %s
                    AND cache_hit_input_tokens IS NOT NULL) AS cache_known,
                COALESCE(SUM(cache_hit_input_tokens) FILTER (WHERE outcome <> 'PREPARED' AND %s
                    AND cache_hit_input_tokens IS NOT NULL), 0)::bigint AS cache_sum,
                count(*) FILTER (WHERE outcome = 'PREPARED' AND ended_at IS NOT NULL AND NOT %s)
                    AS no_send_terminal,
                count(*) FILTER (WHERE outcome <> 'PREPARED' AND NOT %s)
                    AS uncertain_unsent
            FROM public.model_attempt
            WHERE answer_version_id = :answerVersionId
            """.formatted(GENERATION_ATTEMPT, SENT, SENT, SENT, SENT, GENERATION_ATTEMPT, SENT,
                    GENERATION_ATTEMPT, SENT, GENERATION_ATTEMPT, SENT, SENT, SENT, SENT);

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
        Object raw = entities.createNativeQuery(AGGREGATE_SQL)
                .setParameter("answerVersionId", answerVersionId)
                .getSingleResult();
        if (!(raw instanceof Object[] columns) || columns.length < COLUMN_COUNT) {
            throw new IllegalStateException("Answer usage aggregation returned an unexpected row");
        }
        return aggregate(columns);
    }

    private static AnswerUsage aggregate(Object[] columns) {
        long inflightAll = count(columns[0]);
        long inflightOutput = count(columns[1]);
        long measuredAll = count(columns[2]);
        long inputKnown = count(columns[3]);
        long inputSum = count(columns[4]);
        long outputMeasured = count(columns[5]);
        long outputKnown = count(columns[6]);
        long outputSum = count(columns[7]);
        long cacheKnown = count(columns[8]);
        long cacheSum = count(columns[9]);
        long noSendTerminal = count(columns[10]);
        long uncertainUnsent = count(columns[11]);

        AnswerUsage.FieldStatus inputStatus = status(measuredAll, inputKnown, inflightAll,
                noSendTerminal, uncertainUnsent);
        AnswerUsage.FieldStatus cacheStatus = status(measuredAll, cacheKnown, inflightAll,
                noSendTerminal, uncertainUnsent);
        AnswerUsage.FieldStatus outputStatus;
        if (outputMeasured > 0) {
            outputStatus = status(outputMeasured, outputKnown, inflightOutput, noSendTerminal,
                    uncertainUnsent);
        } else if (inflightOutput > 0 || inflightAll > 0) {
            outputStatus = AnswerUsage.FieldStatus.PENDING;
        } else if (uncertainUnsent > 0) {
            outputStatus = AnswerUsage.FieldStatus.UNKNOWN;
        } else if (measuredAll > 0 || noSendTerminal > 0) {
            outputStatus = AnswerUsage.FieldStatus.KNOWN;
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
        if (uncertainUnsent > 0) {
            return AnswerUsage.FieldStatus.UNKNOWN;
        }
        if (noSendTerminal > 0) {
            return AnswerUsage.FieldStatus.KNOWN;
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
