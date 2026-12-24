package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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
        var students = new ArrayList<Map<String, String>>();
        for (int index = 1; index <= count; index++) {
            var credentials = new ArrayList<DemoAccountManifest.Credential>();
            String email = "load-" + index + "@example.test";
            AccountSetup.insertDemo(jdbc, credentials, email, "测试学生" + index, "STUDENT", "NONE");
            UUID id = jdbc.queryForObject("SELECT id FROM public.account WHERE email_normalized = ?", UUID.class, email);
            students.add(Map.of("id", id.toString(), "email", email, "password", credentials.getFirst().password()));
        }
        var path = Files.createFile(directory.resolve("accounts.json"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(path, JSON.writeValueAsString(Map.of("version", 1, "accounts", students,
                "search_terms", List.of("城市热岛", "日照与阴影", "气压", "地表", "水量"))));
    }

    private void observe(boolean drain, int seconds) throws Exception {
        long start = System.nanoTime();
        var samples = new ArrayList<Map<String, Object>>();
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
                          (SELECT count(*) FROM public.course WHERE name LIKE '城市热岛%' AND publication_status='PUBLISHED'),
                          (SELECT coalesce(sum(actual_document_count),0) FROM public.search_index_attempt WHERE status='VERIFIED'),
                          (SELECT count(*) FROM public.async_outbox o JOIN public.qa_generation g ON g.id=o.source_id
                           WHERE o.publish_state='PENDING' AND o.source_type='qa_deadline'
                             AND o.available_at > now() AND g.state IN ('COMPLETED','FAILED')),
                          (SELECT count(*) FROM public.qa_title_task WHERE ended_at IS NULL),
                          (SELECT count(*) FROM public.model_attempt a JOIN public.account u ON u.id=a.account_id
                           WHERE a.outcome='PREPARED' AND a.ended_at IS NULL AND u.email_normalized LIKE 'load-%@example.test'),
                          network.courses, network.sections, network.network_algorithm, network.edges,
                          network.course_k, network.local_k, network.cross_k, network.executions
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
                    samples.add(sample);
                    if (samples.size() % 10 == 1) {
                        Files.writeString(target, JSON.writeValueAsString(samples));
                    }
                    // The scheduled deadline survives completion and is a no-op for terminal answers.
                    if (drain ? rows.getLong(5) == rows.getLong(9) && rows.getLong(6) == 0 && rows.getLong(10) == 0
                                    && (rows.getLong(11) == 0 || elapsed >= 5_000)
                            : rows.getLong(7) > 0 && rows.getLong(1) >= DemoSeed.NETWORK_COURSES && rows.getLong(2) >= 9
                                    && rows.getLong(3) >= DemoSeed.NETWORK_COURSES + 9 && rows.getLong(4) == 0
                                    && rows.getLong(12) >= DemoSeed.NETWORK_COURSES && rows.getLong(13) > 0
                                    && "ejml-f32-v1".equals(rows.getString(14)) && rows.getInt(16) > 0
                                    && rows.getInt(17) > 0 && rows.getInt(18) > 0) return;
                }
                if (elapsed >= seconds * 1000L) throw new IllegalStateException("Readiness timeout");
                Thread.sleep(500);
            }
        } finally {
            Files.writeString(target, JSON.writeValueAsString(samples));
            if (drain) {
                var attempts = jdbc.queryForList("""
                        SELECT a.purpose, a.outcome, a.error_code, b.reservation_status, b.usage_state,
                            a.outbound_state, a.ended_at IS NOT NULL AS ended, count(*) AS calls,
                            count(a.total_tokens) AS usage_receipts, sum(a.tokens_in) AS tokens_in,
                            sum(a.tokens_out) AS tokens_out, sum(b.reserved_cost) AS reserved_cost,
                            sum(b.settled_cost) AS settled_cost,
                            count(*) FILTER (WHERE a.provider_request_id LIKE 'replay-%') AS replay_receipts,
                            sum(a.total_tokens) AS simulated_tokens,
                            percentile_disc(0.95) WITHIN GROUP (ORDER BY latency_ms) AS p95_ms
                        FROM public.model_attempt a
                        LEFT JOIN public.account_llm_budget_reservation b ON b.attempt_id=a.call_id
                        WHERE a.account_id IN
                            (SELECT id FROM public.account WHERE email_normalized LIKE 'load-%@example.test')
                            OR a.purpose IN ('COURSE_INDEX','MATERIAL_INDEX')
                        GROUP BY 1, 2, 3, 4, 5, 6, 7 ORDER BY 1, 2, 3, 4, 5, 6, 7
                        """);
                Files.writeString(directory.resolve("model-attempts.json"), JSON.writeValueAsString(attempts));
                writeQuotaAudit();
                if (attempts.isEmpty()) throw new IllegalStateException("Missing replay evidence");
                for (var row : attempts) {
                    if ("SUCCEEDED".equals(row.get("outcome")) && !row.get("calls").equals(row.get("replay_receipts"))) {
                        throw new IllegalStateException("Successful call without replay receipt");
                    }
                }
            }
        }
    }

    // Preserve SQL NULL and export integer units of 10^-12 credit to avoid floating-point comparisons.
    private void writeQuotaAudit() throws Exception {
        var calls = jdbc.queryForList("""
                SELECT a.call_id, a.account_id, a.purpose, a.outcome, a.error_code,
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
