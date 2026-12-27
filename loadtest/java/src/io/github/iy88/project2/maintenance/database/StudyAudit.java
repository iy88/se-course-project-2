package io.github.iy88.project2.maintenance.database;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Post-run joins for the fixed two-worker diagnostic. Persist only aggregate timings. */
final class StudyAudit {
    private StudyAudit() {
    }

    static void write(Path directory, JdbcTemplate jdbc) throws Exception {
        var received = directory.resolve("study-delivery.json");
        var first = directory.resolve("study-tasks-worker-1.json");
        var second = directory.resolve("study-tasks-worker-2.json");
        try {
            jdbc.setQueryTimeout(10);
            var stages = jdbc.queryForList("""
                    WITH delivered AS (
                        SELECT key::uuid AS id, min(value::bigint) AS received_us
                        FROM (SELECT * FROM jsonb_each_text(?::jsonb)
                              UNION ALL SELECT * FROM jsonb_each_text(?::jsonb)) d
                        GROUP BY key
                    ), delays AS (
                        SELECT s.stage, d.received_us - (extract(epoch FROM s.created_at)*1000000)::bigint AS lag_us
                        FROM public.qa_generation_model_stage s
                        JOIN public.qa_generation g ON g.id=s.generation_id
                        JOIN public.account a ON a.id=g.actor_id
                        LEFT JOIN delivered d ON d.id=s.task_id
                        WHERE a.email_normalized LIKE 'load-%@example.test'
                    )
                    SELECT stage, count(*) AS tasks, count(lag_us) AS delivered, min(lag_us) AS min_us,
                           percentile_disc(0.50) WITHIN GROUP (ORDER BY lag_us) AS p50_us,
                           percentile_disc(0.95) WITHIN GROUP (ORDER BY lag_us) AS p95_us,
                           percentile_disc(0.99) WITHIN GROUP (ORDER BY lag_us) AS p99_us
                    FROM delays GROUP BY stage ORDER BY stage
                    """, Files.readString(first), Files.readString(second));
            var sse = jdbc.queryForList("""
                    WITH receipts AS (
                        SELECT * FROM jsonb_to_recordset(?::jsonb)
                            AS r(phase text, answer_id uuid, first_us bigint, terminal_us bigint)
                    ), events AS (
                        SELECT DISTINCT ON (e.answer_version_id, e.event_type)
                               e.answer_version_id AS id, e.event_type, (extract(epoch FROM e.created_at)*1000000)::bigint AS us
                        FROM public.qa_stream_event e
                        JOIN receipts r ON r.answer_id=e.answer_version_id
                        WHERE (e.event_type='delta' AND e.payload->>'channel'='CONTENT') OR e.event_type='completed'
                        ORDER BY e.answer_version_id, e.event_type, e.seq
                    ), delays AS (
                        SELECT r.phase, r.answer_id, r.first_us-f.us AS first_lag, r.terminal_us-t.us AS terminal_lag
                        FROM receipts r
                        LEFT JOIN events f ON f.id=r.answer_id AND f.event_type='delta'
                        LEFT JOIN events t ON t.id=r.answer_id AND t.event_type='completed'
                    )
                    SELECT phase, count(*) AS receipts, count(DISTINCT answer_id) AS answers,
                           count(first_lag) AS first_matched, count(terminal_lag) AS terminal_matched,
                           min(first_lag) AS first_min_us, min(terminal_lag) AS terminal_min_us,
                           percentile_disc(0.95) WITHIN GROUP (ORDER BY first_lag) AS first_p95_us,
                           percentile_disc(0.95) WITHIN GROUP (ORDER BY terminal_lag) AS terminal_p95_us
                    FROM delays GROUP BY phase ORDER BY phase
                    """, Files.readString(received));
            var dispatch = jdbc.queryForList("""
                    SELECT m.purpose, count(*) AS attempts, count(m.sent_at) AS confirmed,
                           count(*) FILTER (WHERE m.error_code IN
                                ('MODEL_SEND_WINDOW_EXPIRED', 'EMBEDDING_SEND_WINDOW_EXPIRED')) AS expired,
                           count(*) FILTER (WHERE m.send_before IS NULL OR m.provider_permit_expires_at IS NULL
                                OR m.send_before > m.provider_permit_expires_at
                                OR m.sent_at >= m.send_before
                                OR r.send_before IS DISTINCT FROM m.send_before) AS violations,
                           min((extract(epoch FROM m.send_before - m.sent_at) * 1000000)::bigint) AS min_headroom_us
                    FROM public.model_attempt m JOIN public.account a ON a.id = m.account_id
                    LEFT JOIN public.account_llm_budget_reservation r ON r.attempt_id = m.call_id
                    WHERE a.email_normalized LIKE 'load-%@example.test'
                    GROUP BY m.purpose ORDER BY m.purpose
                    """);
            Files.writeString(directory.resolve("study-audit.json"), JsonMapper.builder().build()
                    .writeValueAsString(Map.of("stages", stages, "sse", sse, "dispatch", dispatch)), StandardOpenOption.CREATE_NEW);
        } finally {
            Files.deleteIfExists(received);
            Files.deleteIfExists(first);
            Files.deleteIfExists(second);
        }
    }
}
