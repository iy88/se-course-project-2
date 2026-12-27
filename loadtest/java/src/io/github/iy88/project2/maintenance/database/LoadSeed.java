package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Standalone fixture writer. AccountSetup is the same insertion path as db seed. */
public final class LoadSeed {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final Path directory;
    private final DatabaseSettings database;
    private final ExternalSettings external;
    private final JdbcTemplate jdbc;

    private LoadSeed(Path dir) throws Exception {
        directory = dir;
        String id = dir.getFileName().toString();
        Properties manifest = new Properties();
        try (var reader = Files.newBufferedReader(dir.resolve("ownership.properties"))) {
            manifest.load(reader);
        }
        Path file = dir.resolve(".env.loadtest");
        database = DatabaseSettings.load(file, Map.of());
        database.requireLocalDevelopmentDatabase();
        external = ExternalSettings.load(file, Map.of());
        var source = database.dataSource();
        if (!id.matches("[a-f0-9]{16}") || !id.equals(manifest.getProperty("run.id"))
                || !"ready".equals(manifest.getProperty("run.state"))
                || !("p2lt_" + id).equals(source.getDatabaseName())
                || !("project2-loadtest/" + id).equals(external.required("OSS_PREFIX"))) {
            throw new IllegalStateException("Unexpected seed target");
        }
        jdbc = new JdbcTemplate(source);
    }

    private void seed(int count) throws Exception {
        if (count < 1 || count > 10_000) {
            throw new IllegalArgumentException("Invalid number of students");
        }
        var demo = directory.resolve("demo");
        Files.createDirectory(demo, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        try {
            DemoSeed.seed(database, external, demo);
        } finally {
            try (var files = Files.newDirectoryStream(demo, "demo-accounts-*.json")) {
                for (Path path : files) Files.delete(path);
            }
            Files.delete(demo);
        }
        // Only index calls already present before any role starts belong to the teaching capture.
        var seeded = jdbc.queryForList("""
                SELECT call_id::text FROM public.model_attempt
                WHERE purpose IN ('COURSE_INDEX', 'MATERIAL_INDEX') AND outcome='SUCCEEDED'
                """, String.class);
        Files.writeString(directory.resolve("seed-index-calls.json"), JSON.writeValueAsString(seeded));
        var students = new ArrayList<Map<String, String>>();
        for (int index = 1; index <= count; index++) {
            var credentials = new ArrayList<DemoAccountManifest.Credential>();
            String email = "load-" + index + "@example.test";
            AccountSetup.insertDemo(jdbc, credentials, email, "测试学生" + index, "STUDENT", "NONE");
            UUID id = jdbc.queryForObject("SELECT id FROM public.account WHERE email_normalized = ?", UUID.class, email);
            students.add(Map.of("id", id.toString(), "email", email, "password", credentials.getFirst().password()));
        }
        var catalog = DemoCourseCatalog.read();
        var titles = DemoCourseCatalog.KEYS.stream().map(key -> catalog.get(key).course().name()).toList();
        var path = Files.createFile(directory.resolve("accounts.json"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(path, JSON.writeValueAsString(Map.of("version", 1, "accounts", students,
                "search_terms", titles)));
    }

    private void observe(boolean drain, int seconds) throws Exception {
        long start = System.nanoTime();
        var samples = new ArrayList<Map<String, Object>>();
        int materials = jdbc.queryForObject("""
                SELECT count(DISTINCT subject_id) FROM public.search_vector_snapshot WHERE kind = 'MATERIAL'
                """, Integer.class);
        var target = directory.resolve(drain ? "drain.json" : "publication.json");
        try (var connection = database.dataSource().getConnection(); var statement = connection.createStatement()) {
            statement.setQueryTimeout(5);
            while (true) {
                long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
                try (var rows = statement.executeQuery("""
                        SELECT (SELECT count(*) FROM public.course WHERE publication_status='PUBLISHED'),
                          (SELECT count(*) FROM public.material_version WHERE version_status='AVAILABLE'),
                          (SELECT count(*) FROM public.search_index_attempt WHERE status='VERIFIED'),
                          (SELECT count(*) FROM public.search_index_attempt WHERE status='FAILED'),
                          (SELECT count(*) FROM public.async_outbox WHERE publish_state='PENDING'),
                          (SELECT count(*) FROM public.qa_generation WHERE state IN ('QUEUED','RUNNING')),
                          (SELECT count(*) FROM public.course WHERE name = '概率论基础' AND publication_status='PUBLISHED'),
                          (SELECT coalesce(sum(actual_document_count),0) FROM public.search_index_attempt WHERE status='VERIFIED'),
                          (SELECT count(*) FROM public.async_outbox o JOIN public.qa_generation g ON g.id=o.source_id
                           WHERE o.publish_state='PENDING' AND o.source_type='qa_deadline'
                             AND o.available_at > now() AND g.state IN ('COMPLETED','FAILED')),
                          (SELECT count(*) FROM public.qa_title_task WHERE ended_at IS NULL),
                          (SELECT count(*) FROM public.model_attempt a JOIN public.account u ON u.id=a.account_id
                           WHERE a.outcome='PREPARED' AND a.ended_at IS NULL AND u.email_normalized LIKE 'load-%@example.test'),
                          network.courses, network.sections, network.network_algorithm, network.edges,
                          network.course_k, network.local_k, network.cross_k, network.executions,
                          (SELECT count(*) FROM public.course_section s JOIN public.course c
                             ON c.current_published_content_id=s.content_id WHERE c.publication_status='PUBLISHED'),
                          (SELECT deadlocks FROM pg_catalog.pg_stat_database WHERE datname=current_database()) AS deadlocks
                        FROM (VALUES (1)) singleton(id)
                        LEFT JOIN (
                          SELECT c.network_algorithm, c.course_k, c.local_k, c.cross_k,
                            (SELECT b.execution_epoch FROM public.semantic_compute_batch b
                             WHERE b.batch_id=c.network_projection_id) executions,
                            count(*) FILTER (WHERE p.section_id IS NULL) courses,
                            count(p.section_id) sections,
                            (SELECT count(*) FROM public.semantic_network_neighbor e
                             WHERE e.network_projection_id=c.network_projection_id) edges
                          FROM public.semantic_corpus c JOIN public.semantic_vector_projection p USING (model_generation)
                          JOIN public.course course ON course.id=p.course_id AND course.current_published_content_id=p.content_id
                          WHERE c.inactive_since IS NULL AND c.network_revision=c.corpus_revision
                            AND c.network_projection_id IS NOT NULL AND p.valid_until IS NULL AND p.vector_digest IS NOT NULL
                          GROUP BY c.model_generation
                          ORDER BY c.computed_at DESC LIMIT 1
                        ) network ON true
                        """)) {
                    rows.next();
                    var sample = new java.util.LinkedHashMap<String, Object>(Map.of("elapsed_ms", elapsed, "published_courses", rows.getLong(1),
                            "available_materials", rows.getLong(2), "verified_indexes", rows.getLong(3),
                            "deferred_terminal_deadlines", rows.getLong(9), "inflight_titles", rows.getLong(10),
                            "failed_indexes", rows.getLong(4), "pending_outbox", rows.getLong(5),
                            "inflight_qa", rows.getLong(6), "verified_documents", rows.getLong(8)));
                    sample.put("prepared_model_attempts", rows.getLong(11));
                    sample.put("network_courses", rows.getLong(12));
                    sample.put("network_sections", rows.getLong(13));
                    sample.put("network_algorithm", rows.getString(14));
                    sample.put("network_edges", rows.getLong(15));
                    sample.put("network_course_k", rows.getInt(16));
                    sample.put("network_local_k", rows.getInt(17));
                    sample.put("network_cross_k", rows.getInt(18));
                    sample.put("network_execution_epoch", rows.getLong(19));
                    sample.put("database_deadlocks", rows.getLong("deadlocks"));
                    samples.add(sample);
                    if (samples.size() % 10 == 1) {
                        Files.writeString(target, JSON.writeValueAsString(samples));
                    }
                    // The scheduled deadline survives completion and is a no-op for terminal answers.
                    if (drain ? rows.getLong(5) == rows.getLong(9) && rows.getLong(6) == 0 && rows.getLong(10) == 0
                                    && (rows.getLong(11) == 0 || elapsed >= 5_000)
                            : rows.getLong(7) > 0 && rows.getLong(1) >= DemoSeed.NETWORK_COURSES && materials > 0 && rows.getLong(2) >= materials
                                    && rows.getLong(3) >= DemoSeed.NETWORK_COURSES + materials && rows.getLong(4) == 0
                                    && rows.getLong(12) >= DemoSeed.NETWORK_COURSES && rows.getLong(20) > 0
                                    && rows.getLong(13) >= rows.getLong(20)
                                    && "ejml-f32-v1".equals(rows.getString(14)) && rows.getInt(16) > 0
                                    && rows.getInt(17) > 0 && rows.getInt(18) > 0) {
                        if (rows.getLong("deadlocks") != 0) {
                            throw new IllegalStateException("Database deadlock detected in isolated workload");
                        }
                        return;
                    }
                }
                if (elapsed >= seconds * 1000L) throw new IllegalStateException("Readiness timeout");
                Thread.sleep(500);
            }
        } finally {
            Files.writeString(target, JSON.writeValueAsString(samples));
            if (drain) {
                String seeded = Files.readString(directory.resolve("seed-index-calls.json"));
                var attempts = jdbc.queryForList("""
                        WITH seed AS (SELECT jsonb_array_elements_text(?::jsonb)::uuid AS id)
                        SELECT a.purpose, a.outcome, a.error_code, b.reservation_status, b.usage_state,
                            a.outbound_state, a.ended_at IS NOT NULL AS ended, count(*) AS calls,
                            count(a.total_tokens) AS usage_receipts, sum(a.tokens_in) AS tokens_in,
                            sum(a.tokens_out) AS tokens_out, sum(b.reserved_cost) AS reserved_cost,
                            sum(b.settled_cost) AS settled_cost,
                            count(*) FILTER (WHERE seed.id IS NULL AND a.provider_request_id LIKE 'replay-%') AS replay_receipts,
                            sum(a.total_tokens) AS simulated_tokens,
                            count(seed.id) AS seed_calls,
                            percentile_disc(0.95) WITHIN GROUP (ORDER BY latency_ms) AS p95_ms
                        FROM public.model_attempt a
                        LEFT JOIN seed ON seed.id=a.call_id AND a.outcome='SUCCEEDED' AND a.purpose IN ('COURSE_INDEX','MATERIAL_INDEX')
                        LEFT JOIN public.account_llm_budget_reservation b ON b.attempt_id=a.call_id
                        WHERE a.account_id IN
                            (SELECT id FROM public.account WHERE email_normalized LIKE 'load-%@example.test')
                            OR a.purpose IN ('COURSE_INDEX','MATERIAL_INDEX')
                        GROUP BY 1, 2, 3, 4, 5, 6, 7 ORDER BY 1, 2, 3, 4, 5, 6, 7
                        """, seeded);
                Files.writeString(directory.resolve("model-attempts.json"), JSON.writeValueAsString(attempts));
                writeQuotaAudit();
                writeQaDiagnostics();
                writePracticeAudit();
                if (attempts.isEmpty()) throw new IllegalStateException("Missing replay evidence");
                long restored = 0;
                for (var row : attempts) {
                    long seedCalls = (long) row.get("seed_calls");
                    restored += seedCalls;
                    if ("SUCCEEDED".equals(row.get("outcome"))
                            && (long) row.get("calls") != (long) row.get("replay_receipts") + seedCalls) {
                        throw new IllegalStateException("Successful call without replay receipt");
                    }
                }
                if (restored != JSON.readTree(seeded).size()) {
                    throw new IllegalStateException("Missing historical index calls");
                }
            }
        }
    }

    private void writePracticeAudit() throws Exception {
        var summary = jdbc.queryForMap("""
                WITH published AS (
                    SELECT current_published_content_id AS id FROM public.course WHERE publication_status='PUBLISHED'
                ), papers AS (
                    SELECT p.* FROM public.course_practice p JOIN published c ON c.id=p.content_id
                ), students AS (
                    SELECT id FROM public.account WHERE email_normalized LIKE 'load-%@example.test'
                ), practice_qa AS (
                    SELECT q.course_id, q.section_id, q.origin_snapshot #>> '{practice,questionIndex}' AS question_index
                    FROM public.qa_session q JOIN students s ON s.id=q.owner_id WHERE q.origin_type='PRACTICE'
                )
                SELECT (SELECT count(*) FROM public.course_chapter h JOIN published c ON c.id=h.content_id) AS chapters,
                       (SELECT count(*) FROM papers WHERE section_id IS NULL) AS course_papers,
                       (SELECT count(*) FROM papers WHERE section_id IS NOT NULL) AS section_papers,
                       (SELECT sum(jsonb_array_length(questions)) FROM papers) AS questions,
                       count(*) AS attempts,
                       count(DISTINCT p.content_id) AS attempted_courses,
                       count(DISTINCT p.id) AS attempted_papers,
                       (SELECT count(DISTINCT course_id) FROM practice_qa) AS qa_courses,
                       (SELECT count(*) FROM practice_qa WHERE section_id IS NULL AND question_index IS NULL) AS qa_course_papers,
                       (SELECT count(*) FROM practice_qa WHERE section_id IS NOT NULL AND question_index IS NULL) AS qa_section_papers,
                       (SELECT count(*) FROM practice_qa WHERE section_id IS NULL AND question_index IS NOT NULL) AS qa_course_questions,
                       (SELECT count(*) FROM practice_qa WHERE section_id IS NOT NULL AND question_index IS NOT NULL) AS qa_section_questions,
                       count(*) FILTER (WHERE v.practice_title IS NOT NULL AND NOT v.counts_as_student
                           AND v.content_id=p.content_id AND v.section_id IS NOT DISTINCT FROM p.section_id) AS matched_visits,
                       (SELECT count(*) FROM public.practice_mistake WHERE account_id IN (SELECT id FROM students)) AS mistakes,
                       (SELECT count(*) FROM public.course_favorite WHERE account_id IN (SELECT id FROM students)) AS course_favorites,
                       (SELECT count(*) FROM public.practice_favorite WHERE account_id IN (SELECT id FROM students)) AS practice_favorites
                FROM public.practice_attempt a JOIN students s ON s.id=a.account_id
                JOIN public.course_practice p ON p.id=a.version_id
                LEFT JOIN public.learning_visit v ON v.account_id=a.account_id AND v.visit_id=a.id
                """);
        Files.writeString(directory.resolve("practice-audit.json"), JSON.writeValueAsString(summary));
        if (!summary.get("attempts").equals(summary.get("matched_visits"))
                || (long) summary.get("mistakes") + (long) summary.get("course_favorites")
                        + (long) summary.get("practice_favorites") != 0) {
            throw new IllegalStateException("Mismatched practice visits or residual personal records");
        }
    }

    private void writeQaDiagnostics() throws Exception {
        var titles = jdbc.queryForList("""
                SELECT coalesce(t.task_state, 'MISSING') AS task_state, t.failure_code, count(*) AS tasks,
                       max(t.dispatch_no) AS max_dispatch,
                       count(*) FILTER (WHERE s.title_question_id=q.id AND s.generated_title IS NOT NULL
                          AND m.account_id=g.actor_id AND m.answer_version_id=v.id
                          AND m.purpose='QA_TITLE' AND m.outcome='SUCCEEDED'
                          AND m.outbound_state='SENT' AND m.provider_request_id LIKE 'replay-%') AS matched,
                       percentile_disc(0.95) WITHIN GROUP
                         (ORDER BY extract(epoch FROM t.ended_at-g.ended_at)) AS p95_seconds,
                       max(extract(epoch FROM t.ended_at-g.ended_at)) AS max_seconds
                FROM public.qa_generation g
                JOIN public.account a ON a.id=g.actor_id
                JOIN public.qa_session s ON s.id=g.session_id
                JOIN public.qa_question_version q ON q.id=g.question_version_id
                JOIN public.qa_answer_version v ON v.id=g.answer_version_id
                LEFT JOIN public.qa_title_task t ON t.generation_id=g.id
                LEFT JOIN public.model_attempt m ON m.call_id=t.call_id
                WHERE a.email_normalized LIKE 'load-%@example.test' AND g.state='COMPLETED'
                  AND q.parent_answer_id IS NULL AND v.version_no=1
                GROUP BY 1, 2 ORDER BY 1, 2
                """);
        var stages = jdbc.queryForList("""
                SELECT s.stage, s.task_state, s.failure_code, count(*) AS tasks,
                       count(m.sent_at) AS sent_stages,
                       percentile_disc(0.95) WITHIN GROUP
                         (ORDER BY extract(epoch FROM m.sent_at-s.created_at)) AS p95_to_send_seconds,
                       percentile_disc(0.95) WITHIN GROUP
                         (ORDER BY extract(epoch FROM m.ended_at-s.created_at)) AS p95_to_receipt_seconds
                FROM public.qa_generation_model_stage s
                JOIN public.qa_generation g ON g.id=s.generation_id
                JOIN public.account a ON a.id=g.actor_id
                LEFT JOIN LATERAL (
                    SELECT min(attempt.sent_at) AS sent_at, max(attempt.ended_at) AS ended_at
                    FROM public.model_attempt attempt
                    WHERE attempt.answer_version_id=g.answer_version_id AND attempt.sent_at>=s.created_at
                      AND attempt.sent_at<=s.updated_at AND attempt.purpose=CASE s.stage
                        WHEN 'GENERATE' THEN 'QA_GENERATION' WHEN 'RERANK' THEN 'QA_RERANK'
                        WHEN 'PLAN' THEN 'QA_PLAN' WHEN 'QUERY_EMBEDDING' THEN 'QA_QUERY' END
                ) m ON true
                WHERE a.email_normalized LIKE 'load-%@example.test'
                GROUP BY 1, 2, 3 ORDER BY 1, 2, 3
                """);
        Files.writeString(directory.resolve("qa-diagnostics.json"),
                JSON.writeValueAsString(Map.of("titles", titles, "stages", stages)));
    }

    private void sampleOutbox(int interval) throws Exception {
        var stopped = new java.util.concurrent.CountDownLatch(1);
        Thread.startVirtualThread(() -> {
            try {
                System.in.read();
            } catch (java.io.IOException ignored) {
                // Parent stopped.
            } finally {
                stopped.countDown();
            }
        });
        jdbc.setQueryTimeout(4);
        var path = directory.resolve("outbox.jsonl");
        try (var writer = Files.newBufferedWriter(path)) {
            do {
                var routes = jdbc.queryForList("""
                        SELECT destination, routing_key, count(*) AS created,
                               count(*) FILTER (WHERE publish_state='CONFIRMED') AS confirmed,
                               count(*) FILTER (WHERE publish_state='PENDING') AS pending,
                               count(*) FILTER (WHERE publish_state='PENDING' AND next_publish_at<=now()) AS due,
                               coalesce(sum(publish_attempts),0) AS retries,
                               greatest(0, extract(epoch FROM now() - min(next_publish_at)
                                   FILTER (WHERE publish_state='PENDING'))) AS oldest_due_seconds
                        FROM public.async_outbox
                        WHERE recovery_epoch=(SELECT recovery_epoch FROM public.async_runtime_state WHERE singleton)
                        GROUP BY destination, routing_key ORDER BY destination, routing_key
                        """);
                long timestamp = System.currentTimeMillis();
                var stages = jdbc.queryForList("""
                        SELECT g.stage, coalesce(m.state, 'NONE') AS model_state, count(*) AS active,
                               max(extract(epoch FROM now()-g.accepted_at)) AS oldest_qa_seconds,
                               s.task_state AS stage_state,
                               max(extract(epoch FROM now()-s.created_at)) AS oldest_stage_seconds
                        FROM public.qa_generation g
                        LEFT JOIN public.qa_generation_model_stage s ON s.task_id=g.active_model_task_id
                        LEFT JOIN public.model_task m ON m.id=g.active_model_task_id
                        WHERE g.state IN ('QUEUED','RUNNING')
                        GROUP BY 1, 2, 5 ORDER BY 1, 2, 5
                        """);
                var titles = jdbc.queryForList("""
                        SELECT t.task_state, count(*) AS active,
                               max(extract(epoch FROM now()-g.ended_at)) AS oldest_seconds
                        FROM public.qa_title_task t
                        JOIN public.qa_generation g ON g.id=t.generation_id
                        WHERE t.ended_at IS NULL
                        GROUP BY 1 ORDER BY 1
                        """);
                writer.write(JSON.writeValueAsString(Map.of("timestamp_ms", timestamp,
                        "routes", routes, "qa_stages", stages, "qa_titles", titles)));
                writer.newLine();
                writer.flush();
            } while (!stopped.await(interval, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    // Preserve SQL NULL and export integer units of 10^-12 credit to avoid floating-point comparisons.
    private void writeQuotaAudit() throws Exception {
        var calls = jdbc.queryForList("""
                SELECT a.call_id, a.account_id, a.answer_version_id, a.retry_of_call_id,
                       a.purpose, a.outcome, a.error_code,
                       a.outbound_state, a.sent_at IS NOT NULL AS sent, a.ended_at IS NOT NULL AS ended,
                       a.provider_request_id LIKE 'replay-%' AS replay, a.tokens_in, a.tokens_out,
                       a.total_tokens, a.cache_hit_input_tokens,
                       (a.input_credit_rate * 1000000)::bigint AS input_rate,
                       (a.output_credit_rate * 1000000)::bigint AS output_rate,
                       (a.cache_hit_credit_rate * 1000000)::bigint AS cache_rate,
                       (a.actual_cost * 1e12)::bigint AS actual, b.reservation_status, b.usage_state,
                       (b.reserved_cost * 1e12)::bigint AS reserved, (b.settled_cost * 1e12)::bigint AS settled,
                       b.seven_day_window_id, b.five_hour_window_id
                FROM public.model_attempt a
                JOIN public.account u ON u.id=a.account_id
                LEFT JOIN public.account_llm_budget_reservation b
                  ON b.attempt_id=a.call_id AND b.account_id=a.account_id AND b.reservation_id=a.budget_reservation_id
                WHERE u.email_normalized LIKE 'load-%@example.test' AND u.role='STUDENT'
                ORDER BY a.call_id
                """);
        var windows = jdbc.queryForList("""
                SELECT w.window_id, w.account_id, w.window_type, (w.reserved_cost * 1e12)::bigint AS reserved,
                       (w.settled_cost * 1e12)::bigint AS settled
                FROM public.account_llm_quota_window w JOIN public.account u ON u.id=w.account_id
                WHERE u.email_normalized LIKE 'load-%@example.test' AND u.role='STUDENT'
                ORDER BY w.window_id
                """);
        Files.writeString(directory.resolve("quota-audit.json"),
                JSON.writeValueAsString(Map.of("calls", calls, "windows", windows)));
    }

    public static void main(String[] args) {
        var report = System.err;
        var discard = new java.io.PrintStream(java.io.OutputStream.nullOutputStream());
        System.setOut(discard);
        System.setErr(discard);
        try {
            LoadSeed seed = new LoadSeed(Path.of(args[1]));
            int n = Integer.parseInt(args[2]);
            switch (args[0]) {
                case "sample" -> seed.sampleOutbox(n);
                case "study" -> StudyAudit.write(seed.directory, seed.jdbc);
                case "seed" -> seed.seed(n);
                case "publish", "drain" -> seed.observe(args[0].equals("drain"), n);
                default -> throw new IllegalArgumentException();
            }
        } catch (Exception error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                report.println("Fixture operation failed: " + cause.getClass().getSimpleName());
            }
            System.exit(1);
        }
    }
}
