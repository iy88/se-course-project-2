package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.cli.Maintenance;
import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.HeadObjectResult;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import io.github.iy88.project2.oss.OssConnection;
import org.mockito.Mockito;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class PostgresqlIT {

    @TempDir
    Path directory;

    @Test
    void migratesEmptyDatabaseAndPreservesExistingRowsOnSeedRetry() throws Exception {
        Path file = Path.of(System.getProperty("it.envFile"));
        var settings = DatabaseSettings.load(file, Map.of());
        settings.requireLocalDevelopmentDatabase();

        var jdbc = new JdbcTemplate(settings.dataSource());
        var owner = new JdbcTemplate(settings.ownerDataSource());
        assertEquals(0, owner.queryForObject("""
                SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname = 'public'
                """, Integer.class), "Use a fresh integration database");
        assertEquals(18, owner.queryForObject("SHOW server_version_num", Integer.class) / 10000);

        var permissionsBeforeAuthenticationFailure = databasePermissions(owner);
        assertThrows(SQLException.class, () -> Maintenance.run(new String[]{"db", "migrate", "--env-file=" + file},
                Map.of("DATABASE_PASSWORD", UUID.randomUUID().toString())));
        assertEquals(permissionsBeforeAuthenticationFailure, databasePermissions(owner));

        migrate(file);
        String migrationHistory = "SELECT * FROM public.flyway_schema_history ORDER BY installed_rank";
        var installed = owner.queryForList(migrationHistory);
        assertFalse(installed.isEmpty());
        migrate(file);
        assertEquals(installed, owner.queryForList(migrationHistory));
        assertFalse(jdbc.queryForObject("SELECT has_schema_privilege(current_user, 'public', 'CREATE')",
                Boolean.class));
        assertFalse(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'public.flyway_schema_history', 'SELECT')
                """, Boolean.class));
        assertFlywayFailurePreservesPermissions(file, owner);

        Path production = writeProductionEnv(settings);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.async_runtime_state", Integer.class));
        assertAsyncRuntimeInitialization(production, jdbc);
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN'");
        RedriveChecks.verify(file, jdbc, owner);
        try (var oss = Mockito.mockStatic(OssConnection.class)) {
            var client = demoOssClient();
            oss.when(() -> OssConnection.open("cn-test", "https://oss-cn-test.aliyuncs.com", "test", "test"))
                    .thenReturn(client);
            assertAccountSetup(production, settings, jdbc, owner);
            assertPracticeHistory(jdbc);
            assertReplayedQa(jdbc);
        }
    }

    private static OSSClient demoOssClient() {
        var client = Mockito.mock(OSSClient.class);
        var objects = new HashMap<String, HeadObjectResult>();
        Mockito.when(client.putObject(Mockito.any(PutObjectRequest.class))).thenAnswer(call -> {
            PutObjectRequest request = call.getArgument(0);
            var head = Mockito.mock(HeadObjectResult.class);
            Mockito.when(head.contentLength()).thenReturn(request.contentLength().longValue());
            Mockito.when(head.contentType()).thenReturn(request.contentType());
            if (request.bucket().equals("test-qa") && request.contentType().equals("application/pdf")) {
                Mockito.when(head.expiration()).thenReturn(
                        "expiry-date=\"Thu, 01 Jan 2099 00:00:00 GMT\", rule-id=\"qa-demo\"");
            }
            objects.put(request.bucket() + "/" + request.key(), head);
            return null;
        });
        Mockito.when(client.headObject(Mockito.any(HeadObjectRequest.class))).thenAnswer(call -> {
            HeadObjectRequest request = call.getArgument(0);
            return objects.get(request.bucket() + "/" + request.key());
        });
        return client;
    }

    private static void assertPracticeHistory(JdbcTemplate jdbc) {
        assertTrue(jdbc.queryForObject("""
                SELECT coalesce(bool_and(EXISTS (
                    SELECT 1 FROM public.course_practice p
                    JOIN public.course_content c ON c.id = p.content_id
                    JOIN public.learning_visit v ON v.content_id = c.id AND v.course_id = c.course_id
                    WHERE p.id = a.version_id AND v.visit_id = a.id AND v.account_id = a.account_id
                      AND v.section_id IS NOT DISTINCT FROM p.section_id AND v.practice_title IS NOT NULL
                )), false) FROM public.practice_attempt a
                """, Boolean.class), "Practice attempts must appear in the learner's course history");
        assertTrue(jdbc.queryForObject("""
                SELECT coalesce(bool_and(EXISTS (
                    SELECT 1 FROM public.practice_attempt a JOIN public.course_practice p ON p.id = a.version_id
                    WHERE a.id = m.attempt_id AND a.account_id = m.account_id AND p.id = m.version_id
                      AND m.snapshot = (p.questions -> m.question_index)
                      AND m.selection = (a.selections ->> m.question_index)::int
                      AND m.selection <> (m.snapshot ->> 'answer')::int
                )), false) FROM public.practice_mistake m
                """, Boolean.class), "Notebook entries must preserve the missed question and the learner's choice");
    }

    private static void assertReplayedQa(JdbcTemplate jdbc) {
        assertTrue(jdbc.queryForObject("""
                SELECT coalesce(bool_and(EXISTS (
                    SELECT 1 FROM public.course_practice p JOIN public.course_content c ON c.id = p.content_id
                    WHERE p.id = (s.origin_snapshot #>> '{practice,versionId}')::uuid
                      AND c.id = (s.origin_snapshot #>> '{practice,publication,contentId}')::uuid
                      AND c.course_id = s.course_id AND p.section_id IS NOT DISTINCT FROM s.section_id
                )), false) FROM public.qa_session s WHERE s.origin_type = 'PRACTICE'
                """, Boolean.class), "Replayed practice questions must resolve to the installed publication");
        assertTrue(jdbc.queryForObject("""
                WITH usage_by_answer AS (
                    SELECT answer_version_id, sum(tokens_in) AS inputs,
                           sum(tokens_out) FILTER (WHERE operation = 'GENERATION') AS outputs,
                           sum(cache_hit_input_tokens) FILTER (WHERE operation = 'GENERATION') AS hits
                    FROM public.model_attempt WHERE purpose <> 'QA_TITLE' GROUP BY answer_version_id
                )
                SELECT coalesce(bool_and(((e.payload -> 'queryTokenUsage') @> jsonb_build_object(
                    'inputTokens', u.inputs, 'outputTokens', u.outputs, 'cacheHitInputTokens', u.hits
                )) IS TRUE), false)
                FROM public.qa_stream_event e LEFT JOIN usage_by_answer u USING (answer_version_id)
                WHERE e.event_type = 'completed'
                """, Boolean.class), "Displayed turn usage must reconcile with the replayed model calls");
        assertTrue(jdbc.queryForObject("""
                SELECT coalesce(bool_and(EXISTS (
                    SELECT 1 FROM public.notification n JOIN public.feedback f ON f.feedback_id = i.subject_id
                    WHERE n.outbox_id = i.id AND n.recipient_id = f.submitter_id
                )), false) FROM public.notification_outbox i WHERE i.event_type = 'FEEDBACK_REPLIED'
                """, Boolean.class), "Feedback replies must reach the original submitter");
    }

    private void assertAsyncRuntimeInitialization(Path production, JdbcTemplate jdbc) throws Exception {
        var runtimeSettings = DatabaseSettings.load(production, Map.of());
        assertTrue(AsyncRuntimeInitializer.initialize(runtimeSettings));
        UUID epoch = jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
        assertEquals("OPEN", jdbc.queryForObject("SELECT gate_state FROM public.async_runtime_state", String.class));
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
        assertFalse(AsyncRuntimeInitializer.initialize(runtimeSettings, "sk03-other"));
        assertEquals(Map.of("gate_state", "FENCED", "recovery_epoch", epoch, "topology_version", "sk03-test"),
                jdbc.queryForMap("SELECT gate_state, recovery_epoch, topology_version FROM public.async_runtime_state"));
    }

    private void assertAccountSetup(Path production, DatabaseSettings settings, JdbcTemplate jdbc,
            JdbcTemplate owner) throws Exception {
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        Path outputDirectory = production.getParent().resolve(".project2");
        Files.writeString(outputDirectory, "not a directory");
        var before = seedSnapshot(jdbc);
        assertThrows(UncheckedIOException.class, () -> Maintenance.run(
                new String[]{"db", "seed", "--env-file=" + production}, Map.of()));
        assertEquals(before, seedSnapshot(jdbc));
        Files.delete(outputDirectory);

        String operator = "operator@example.test";
        var notified = new CountDownLatch(1);
        try (var listener = new PostgresNotificationListener(settings.dataSource(),
                Map.of(PostgresNotificationChannels.ADMIN_INVITATION, notified::countDown))) {
            listener.start();
            assertTrue(listener.awaitReady(Duration.ofSeconds(5)));
            Maintenance.run(accountInviteArgs(production, " Operator@example.test "), Map.of());
            assertTrue(notified.await(5, TimeUnit.SECONDS));
        }
        assertEquals(AccountSetup.AdminInvitationResult.ALREADY_PENDING,
                AccountSetup.inviteAdministrator(settings, operator));
        assertTrue(jdbc.queryForObject("""
                SELECT expires_at - created_at = ? * interval '1 millisecond'
                FROM public.account_invitation WHERE email_normalized = ?
                """, Boolean.class, settings.invitationTtl().toMillis(), operator));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        jdbc.update("""
                UPDATE public.account_invitation SET created_at = clock_timestamp() - interval '2 days',
                    expires_at = clock_timestamp() - interval '1 day'
                WHERE email_normalized = ?
                """, operator);
        assertEquals(AccountSetup.AdminInvitationResult.CREATED, AccountSetup.inviteAdministrator(settings, operator));
        assertEquals(List.of("EXPIRED", "PENDING"), jdbc.queryForList("""
                SELECT invitation_status FROM public.account_invitation
                WHERE email_normalized = ? ORDER BY invitation_status
                """, String.class, operator));

        Path local = production.resolveSibling(".env.local-demo");
        Files.writeString(local, Files.readString(production).replace("APP_ENV=prod", "APP_ENV=dev"));
        assertDemoManifest(local, production, jdbc, owner);
        String activeAccount = """
                SELECT email_normalized FROM public.account WHERE role = ? AND account_status = 'ENABLED' LIMIT 1
                """;
        String admin = jdbc.queryForObject(activeAccount, String.class, "ADMIN");
        String student = jdbc.queryForObject(activeAccount, String.class, "STUDENT");
        assertEquals(AccountSetup.AdminInvitationResult.ALREADY_ACTIVE,
                AccountSetup.inviteAdministrator(settings, admin));
        assertThrows(IllegalArgumentException.class, () -> AccountSetup.inviteAdministrator(settings, student));
    }

    private static String[] accountInviteArgs(Path file, String email) {
        return new String[]{"account", "create-admin", "--env-file=" + file, "--email", email};
    }

    private void assertDemoManifest(Path file, Path production, JdbcTemplate jdbc, JdbcTemplate owner)
            throws Exception {
        Path output = directory.resolve("run").resolve("credentials");
        String[] args = {"db", "seed", "--env-file=" + file, "--output-dir=" + output};
        assertThrows(IllegalArgumentException.class, () -> Maintenance.run(args,
                Map.of("DATABASE_URL", "jdbc:postgresql://127.0.0.1:1/other")));
        assertFalse(Files.exists(output));
        assertFailedSeedRollsBack(owner, file);
        String result = Maintenance.run(args, Map.of());
        Path manifest;
        try (var files = Files.list(output)) {
            manifest = files.findFirst().orElseThrow();
        }
        assertTrue(result.contains(manifest.toString()));
        if (Files.getFileStore(manifest).supportsFileAttributeView("posix")) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(manifest));
        }
        var accounts = JsonMapper.builder().build().readTree(Files.readString(manifest)).required("accounts");
        assertFalse(accounts.isEmpty());
        var before = seedSnapshot(jdbc);
        String retry = Maintenance.run(new String[]{"db", "seed", "--env-file=" + production,
                "--output-dir=" + output}, Map.of());
        assertEquals(before, seedSnapshot(jdbc));
        try (var files = Files.list(output)) {
            assertEquals(List.of(manifest), files.toList());
        }
        var emails = new HashSet<>(jdbc.queryForList("SELECT email_normalized FROM public.account", String.class));
        var passwords = new HashSet<String>();
        for (var account : accounts) {
            String email = account.required("email").asString();
            String password = account.required("password").asString();
            assertTrue(emails.remove(email));
            assertTrue(passwords.add(password));
            assertFalse(result.contains(password));
            assertFalse(retry.contains(password));
            assertTrue(AccountPasswordHash.matches(password.toCharArray(), jdbc.queryForObject(
                    "SELECT password_hash FROM public.account WHERE email_normalized = ?", String.class, email)));
        }
        assertTrue(emails.isEmpty());
    }

    private void assertFailedSeedRollsBack(JdbcTemplate owner, Path file) throws Exception {
        var before = seedSnapshot(owner);
        owner.execute("""
                CREATE OR REPLACE FUNCTION public.project2_test_fail_notify() RETURNS trigger AS $$
                BEGIN
                    RAISE EXCEPTION 'interrupted demo seed' USING ERRCODE = 'P5001';
                END;
                $$ LANGUAGE plpgsql
                """);
        owner.execute("""
                CREATE TRIGGER project2_test_fail_notify BEFORE INSERT ON public.notification_outbox
                FOR EACH ROW EXECUTE FUNCTION public.project2_test_fail_notify()
                """);
        try {
            Throwable cause = assertThrows(RuntimeException.class, () -> Maintenance.run(new String[]{"db", "seed",
                    "--env-file=" + file, "--output-dir=" + directory.resolve("rollback")}, Map.of()));
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            assertTrue(cause instanceof SQLException sql && "P5001".equals(sql.getSQLState()),
                    "The seed must reach the injected database failure before rollback");
        } finally {
            owner.execute("DROP TRIGGER IF EXISTS project2_test_fail_notify ON public.notification_outbox");
            owner.execute("DROP FUNCTION IF EXISTS public.project2_test_fail_notify()");
        }
        assertEquals(before, seedSnapshot(owner));
        Path rollback = directory.resolve("rollback");
        if (Files.exists(rollback)) {
            try (var files = Files.list(rollback)) {
                assertTrue(files.findAny().isEmpty());
            }
        }
    }

    private static List<String> seedSnapshot(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT 'account:' || id FROM public.account
                UNION ALL SELECT 'course:' || id FROM public.course_content
                UNION ALL SELECT 'material:' || id FROM public.material_version
                UNION ALL SELECT 'practice:' || id FROM public.course_practice
                UNION ALL SELECT 'attempt:' || id FROM public.practice_attempt
                UNION ALL SELECT 'mistake:' || id FROM public.practice_mistake
                UNION ALL SELECT 'course-favorite:' || id FROM public.course_favorite
                UNION ALL SELECT 'practice-favorite:' || id FROM public.practice_favorite
                UNION ALL SELECT 'visit:' || event_id FROM public.learning_visit
                UNION ALL SELECT 'session:' || id FROM public.qa_session
                UNION ALL SELECT concat('attachment:', id, ':', expires_at) FROM public.qa_attachment
                UNION ALL SELECT 'call:' || call_id FROM public.model_attempt
                UNION ALL SELECT 'notification:' || id FROM public.notification_outbox
                UNION ALL SELECT 'outbox:' || message_id FROM public.async_outbox
                ORDER BY 1
                """, String.class);
    }

    private Path writeProductionEnv(DatabaseSettings settings) throws Exception {
        var properties = new Properties();
        properties.setProperty("APP_ENV", "prod");
        properties.setProperty("RABBITMQ_TOPOLOGY_VERSION", "sk03-test");
        properties.setProperty("DATABASE_URL", settings.url());
        properties.setProperty("DATABASE_USERNAME", settings.username());
        properties.setProperty("ACCOUNT_INVITATION_TTL", settings.invitationTtl().toString());
        properties.setProperty("DATABASE_PASSWORD", settings.password());
        properties.setProperty("OSS_MATERIAL_BUCKET", "test-material");
        properties.setProperty("OSS_QA_BUCKET", "test-qa");
        properties.setProperty("OSS_PREFIX", "test/demo");
        properties.setProperty("OSS_REGION", "cn-test");
        properties.setProperty("OSS_ENDPOINT", "https://oss-cn-test.aliyuncs.com");
        properties.setProperty("OSS_ACCESS_KEY_ID", "test");
        properties.setProperty("OSS_ACCESS_KEY_SECRET", "test");
        properties.setProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "20");
        properties.setProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "30");
        properties.setProperty("APP_LLM_QUOTA_PRICING_VERSION", "test-pricing");
        Path file = directory.resolve(".env.maintenance");
        try (var writer = Files.newBufferedWriter(file)) {
            properties.store(writer, null);
        }
        return file;
    }

    private void assertFlywayFailurePreservesPermissions(Path file, JdbcTemplate owner) {
        owner.execute("GRANT CREATE ON SCHEMA public TO PUBLIC");
        String permissions = databasePermissions(owner);
        owner.update("UPDATE public.flyway_schema_history SET checksum = checksum + 1 WHERE checksum IS NOT NULL");
        try {
            assertThrows(FlywayValidateException.class, () -> migrate(file));
            assertEquals(permissions, databasePermissions(owner));
        } finally {
            owner.update("UPDATE public.flyway_schema_history SET checksum = checksum - 1 WHERE checksum IS NOT NULL");
            owner.execute("REVOKE CREATE ON SCHEMA public FROM PUBLIC");
        }
    }

    private String databasePermissions(JdbcTemplate owner) {
        return owner.queryForObject("""
                SELECT json_build_array(datacl, nspacl)::text
                FROM pg_database
                CROSS JOIN pg_namespace
                WHERE datname = current_database() AND nspname = 'public'
                """, String.class);
    }

    private static void migrate(Path file) throws Exception {
        Maintenance.run(new String[]{"db", "migrate", "--env-file=" + file}, Map.of());
    }
}
