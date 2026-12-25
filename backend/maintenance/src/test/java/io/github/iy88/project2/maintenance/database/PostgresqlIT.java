package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.cli.Maintenance;
import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.qa.QaGenerationOptions;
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

        assertTrue(execute("migrate", file).matches("Applied migrations: [1-9][0-9]*"));
        assertEquals("Applied migrations: 0", execute("migrate", file));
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
            assertSeededRows(jdbc);
            assertSeededNotifications(jdbc);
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

    private static void assertSeededNotifications(JdbcTemplate jdbc) {
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*)
                FROM public.course_review_request request
                WHERE request.status = 'OPEN' AND NOT EXISTS (
                    SELECT 1 FROM public.notification notification
                    JOIN public.notification_outbox intent ON intent.id = notification.outbox_id
                    JOIN public.account recipient ON recipient.id = notification.recipient_id
                    WHERE intent.subject_type = 'COURSE_REVIEW_REQUEST' AND intent.subject_id = request.id
                      AND intent.event_type = 'COURSE_REVIEW_SUBMITTED'
                      AND recipient.email_normalized = 'admin@example.test')
                """, Integer.class));
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM public.notification notification
                JOIN public.notification_outbox intent ON intent.id = notification.outbox_id
                JOIN public.account recipient ON recipient.id = notification.recipient_id
                WHERE intent.subject_type = 'COURSE_MAINTENANCE_ITEM'
                  AND recipient.email_normalized = 'admin@example.test'
                """, Integer.class) > 0);
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM public.notification notification
                JOIN public.notification_outbox intent ON intent.id = notification.outbox_id
                JOIN public.feedback feedback ON feedback.feedback_id = intent.subject_id
                JOIN public.account recipient ON recipient.id = notification.recipient_id
                WHERE intent.event_type = 'FEEDBACK_REPLIED'
                  AND recipient.email_normalized = 'student@example.test'
                  AND notification.recipient_id = feedback.submitter_id
                """, Integer.class) > 0);
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM public.notification notification
                JOIN public.notification_outbox intent ON intent.id = notification.outbox_id
                JOIN public.feedback feedback ON feedback.feedback_id = intent.subject_id
                JOIN public.account recipient ON recipient.id = notification.recipient_id
                WHERE intent.event_type = 'FEEDBACK_REPLIED'
                  AND feedback.target_type = 'ANSWER'
                  AND feedback.feedback_type = 'ANSWER_ERROR'
                  AND recipient.email_normalized = 'student@example.test'
                  AND notification.recipient_id = feedback.submitter_id
                """, Integer.class) > 0);
    }

    private void assertSeededRows(JdbcTemplate jdbc) throws IOException {
        assertEquals(100, jdbc.queryForObject("SELECT count(*) FROM public.course_content", Integer.class));
        assertEquals(49, jdbc.queryForObject("""
                SELECT count(DISTINCT cover_object_key) FROM public.course_content
                WHERE cover_object_key IS NOT NULL AND cover_media_type = 'image/jpeg'
                """, Integer.class));
        assertEquals(100, jdbc.queryForObject("""
                SELECT count(*) FROM public.course_content
                WHERE cover_object_key LIKE 'test/demo/course-cover/%' AND cover_media_type = 'image/jpeg'
                """, Integer.class));
        assertEquals(15, jdbc.queryForObject("SELECT count(*) FROM public.material_file", Integer.class));
        assertEquals(15, jdbc.queryForObject(
                "SELECT count(*) FROM public.material_extraction WHERE extraction_status = 'READY'", Integer.class));
        assertTrue(jdbc.queryForObject(
                "SELECT count(*) FROM public.material_extraction_block", Integer.class) > 0);
        assertEquals(12, jdbc.queryForObject("SELECT count(*) FROM public.material_review", Integer.class));
        assertEquals(9, jdbc.queryForObject("""
                SELECT count(*) FROM public.material_version version
                JOIN public.material_extraction extraction ON extraction.material_version_id = version.id
                WHERE version.version_status = 'APPROVED_PENDING_PUBLICATION'
                  AND version.index_input_digest = extraction.content_hash
                """, Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.material_version
                WHERE version_status = 'APPROVED_PENDING_PUBLICATION'
                  AND (index_input_digest IS NULL OR btrim(index_input_digest) = '')
                """, Integer.class));
        assertEquals(9, jdbc.queryForObject(
                "SELECT count(*) FROM public.async_outbox WHERE routing_key = 'qa.index.write'", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM public.async_outbox WHERE routing_key = 'material.extract'", Integer.class));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.search_index_attempt
                WHERE kind = 'MATERIAL' AND status = 'PENDING'
                """, Integer.class));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.search_index_attempt
                WHERE kind = 'COURSE' AND status = 'PENDING'
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.course_publication publication
                WHERE publication.status = 'PENDING'
                  AND (EXISTS (SELECT 1 FROM public.course_binding binding
                               WHERE binding.content_id = publication.content_id)
                    OR EXISTS (SELECT 1 FROM public.course_section_reference reference
                               WHERE reference.content_id = publication.content_id))
                """, Integer.class));
        assertEquals(7, jdbc.queryForObject("SELECT count(*) FROM public.course_review_material", Integer.class));
        assertEquals(7, jdbc.queryForObject("""
                SELECT count(*) FROM public.material_version
                WHERE joint_review_request_id IS NOT NULL
                """, Integer.class));
        assertEquals(7, jdbc.queryForObject("""
                SELECT count(*) FROM public.course_review_material material
                JOIN public.course_review_request request ON request.id = material.review_request_id
                JOIN public.course_content candidate ON candidate.id = request.candidate_content_id
                WHERE request.status = 'APPROVED' AND request.type = 'FIRST_PUBLISH'
                  AND candidate.kind = 'PUBLISHED'
                """, Integer.class));
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM public.course_review_request request
                JOIN public.course_content candidate ON candidate.id = request.publication_content_id
                WHERE request.status = 'APPROVED' AND candidate.kind = 'PUBLISHED'
                  AND EXISTS (SELECT 1 FROM public.course_binding binding
                              WHERE binding.content_id = candidate.id)
                  AND EXISTS (SELECT 1 FROM public.course_section_reference reference
                              WHERE reference.content_id = candidate.id)
                """, Integer.class) >= 1);
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.material_version version
                JOIN public.material material ON material.id = version.material_id
                JOIN public.search_index_attempt attempt ON attempt.kind = 'MATERIAL'
                  AND attempt.subject_id = material.id AND attempt.candidate_id = version.id
                  AND attempt.publication_epoch = material.source_revision + 1
                  AND attempt.input_digest = version.index_input_digest
                  AND attempt.file_set_fingerprint = version.file_set_fingerprint
                WHERE version.version_status = 'APPROVED_PENDING_PUBLICATION'
                """, Integer.class));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.course_publication publication
                JOIN public.search_index_attempt attempt ON attempt.kind = 'COURSE'
                  AND attempt.subject_id = publication.course_id
                  AND attempt.candidate_id = publication.content_id
                  AND attempt.publication_epoch = publication.publication_epoch
                  AND attempt.input_digest = publication.input_digest
                WHERE publication.status = 'PENDING'
                """, Integer.class));
        assertJointMainCourseSeed(jdbc);
        assertReviewPreviousSnapshots(jdbc);
        assertDemoCourseCatalog(jdbc);
        assertLearningHistory(jdbc);
        assertQaSeed(jdbc);
        assertSeededTitles(jdbc);
        assertRecordedOutputs(jdbc);
        assertEquals(90, jdbc.queryForObject("SELECT count(*) FROM public.model_attempt", Integer.class));
    }

    private static void assertRecordedOutputs(JdbcTemplate jdbc) {
        var named = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        var rows = jdbc.queryForList("""
                SELECT generation_id, task_id, answer_version_id FROM public.qa_llm_call_trace
                WHERE purpose = 'QA_GENERATION'
                """);
        assertEquals(8, rows.size());
        for (var row : rows) {
            var params = new HashMap<String, Object>();
            params.put("generationId", row.get("generation_id"));
            params.put("taskId", row.get("task_id"));
            params.put("answerId", row.get("answer_version_id"));
            params.put("sealed", true);
            String check = io.github.iy88.project2.qa.generation.QaGenerationRepository.RECORDED_OUTPUT;
            assertEquals(true, named.queryForObject(check, params, Boolean.class));
            params.put("sealed", false);
            assertEquals(false, named.queryForObject(check, params, Boolean.class));
            params.put("sealed", true);
            params.put("taskId", UUID.randomUUID());
            assertEquals(false, named.queryForObject(check, params, Boolean.class));
        }
    }

    private static void assertDemoCourseCatalog(JdbcTemplate jdbc) {
        assertEquals(43, jdbc.queryForObject(
                "SELECT count(*) FROM public.async_outbox WHERE routing_key = 'course.search'", Integer.class));
        assertEquals(8, jdbc.queryForObject("""
                SELECT count(*) FROM (
                    SELECT candidate.id FROM public.course_content candidate
                    JOIN public.course_category category ON category.id = candidate.category_id
                    JOIN public.course_publication publication ON publication.content_id = candidate.id
                    JOIN public.course_section section ON section.content_id = candidate.id
                    WHERE category.name IN ('计算机网络', '数据库系统') AND publication.status = 'PENDING'
                    GROUP BY candidate.id
                    HAVING count(*) = 3 AND count(DISTINCT section.body_markdown) = 3
                       AND min(length(btrim(section.body_markdown))) >= 80
                ) courses
                """, Integer.class));
        List<String> categories = List.of("自然地理", "城乡规划", "大气科学", "生态学", "水文学", "环境史",
                "地理信息科学", "环境监测", "计算机网络", "数据库系统");
        List<String> coveredCategories = jdbc.queryForList("""
                SELECT category.name
                FROM public.course_category category
                JOIN public.course_content candidate ON candidate.category_id = category.id
                JOIN public.course course ON course.id = candidate.course_id
                JOIN public.course_review_request review ON review.publication_content_id = candidate.id
                JOIN public.course_publication publication ON publication.content_id = candidate.id
                JOIN public.async_outbox task ON task.event_or_task_id = candidate.id
                WHERE category.status = 'ACTIVE' AND review.type = 'FIRST_PUBLISH' AND review.status = 'APPROVED'
                  AND course.publication_status = 'PENDING_PUBLICATION' AND course.current_published_content_id IS NULL
                  AND publication.status = 'PENDING' AND publication.receipt_checked_at IS NULL
                  AND task.routing_key = 'course.search' AND task.publish_state = 'PENDING'
                  AND candidate.cover_object_key IS NOT NULL AND candidate.cover_media_type = 'image/jpeg'
                  AND EXISTS (SELECT 1 FROM public.course_section section
                             WHERE section.content_id = candidate.id AND length(btrim(section.body_markdown)) >= 80)
                GROUP BY category.id, category.name
                HAVING count(DISTINCT course.id) >= 4
                """, String.class);
        assertEquals(categories.stream().sorted().toList(), coveredCategories.stream().sorted().toList());
    }

    private static void assertLearningHistory(JdbcTemplate jdbc) {
        assertEquals(28, jdbc.queryForObject(
                "SELECT count(*) FROM public.async_outbox WHERE routing_key = 'semantic.learning.confirmed'",
                Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.semantic_profile", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.semantic_network_neighbor", Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.semantic_corpus WHERE network_projection_id IS NOT NULL
                """, Integer.class));
        assertEquals(List.of("课表能复用多久", "用 ETag 核对版本", "两次查询都看见余量一", "让扣座带上条件",
                "选课记录写失败怎么办", "超时能确定失败吗", "用唯一约束挡住重复选课"), computingHistory(jdbc, "student"));
        assertEquals(List.of("手排一棵小索引树", "联合索引的列顺序", "用执行计划核对猜想", "两次查询都看见余量一",
                "让扣座带上条件"), computingHistory(jdbc, "field6"));
        assertEquals(List.of("浏览器先问谁", "沿着委派找到答案", "旧地址还会用多久", "给字节编号",
                "中间一段丢了"), computingHistory(jdbc, "field7"));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.learning_visit visit
                JOIN public.account account ON account.id = visit.account_id
                WHERE account.email_normalized = 'field4@example.test'
                """, Integer.class));
    }

    private static List<String> computingHistory(JdbcTemplate jdbc, String student) {
        return jdbc.queryForList("""
                SELECT section.title FROM public.learning_visit visit
                JOIN public.account account ON account.id = visit.account_id
                JOIN public.course_content content ON content.id = visit.content_id
                  AND content.course_id = visit.course_id
                JOIN public.course_publication publication ON publication.content_id = content.id
                JOIN public.course_category category ON category.id = content.category_id
                JOIN public.course_section section
                  ON section.content_id = visit.content_id AND section.section_id = visit.section_id
                WHERE account.email_normalized = ? AND visit.counts_as_student
                  AND category.name IN ('计算机网络', '数据库系统')
                ORDER BY visit.occurred_at
                """, String.class, student + "@example.test");
    }

    private static void assertSeededTitles(JdbcTemplate jdbc) {
        assertEquals(5, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_session s
                JOIN public.qa_question_version q ON q.session_id = s.id AND q.id = s.title_question_id
                JOIN public.qa_generation g ON g.question_version_id = q.id
                JOIN public.qa_title_task t ON t.generation_id = g.id AND t.task_state = 'SUCCEEDED'
                JOIN public.qa_llm_call c ON c.generation_id = t.generation_id AND c.stage = 'TITLE'
                    AND t.call_id = c.call_id
                JOIN public.model_attempt a ON a.call_id = c.call_id AND a.purpose = 'QA_TITLE'
                WHERE q.parent_answer_id IS NULL AND q.version_no = 1 AND length(s.generated_title) > 0
                    AND a.outcome = 'SUCCEEDED' AND a.tokens_in > 0 AND a.tokens_out > 0
                """, Integer.class));
    }

    private void assertQaSeed(JdbcTemplate jdbc) {
        UUID student = jdbc.queryForObject(
                "SELECT id FROM public.account WHERE email_normalized = 'student@example.test'", UUID.class);
        assertEquals(5, jdbc.queryForObject("SELECT count(*) FROM public.qa_session", Integer.class));
        assertEquals(3, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_session
                WHERE owner_id = ? AND deleted_at IS NULL
                """, Integer.class, student));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_session
                WHERE origin_type = 'SECTION' AND archived_at IS NULL AND history_revision = 4
                  AND active_answer_id IS NOT NULL
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_session session
                JOIN public.qa_answer_version answer ON answer.id = session.active_answer_id
                JOIN public.qa_llm_message message ON message.answer_version_id = answer.id
                WHERE session.origin_type = 'SECTION' AND answer.state = 'COMPLETED'
                  AND message.message_status = 'COMPLETED' AND length(message.content) > 0
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_session
                WHERE origin_type = 'MATERIAL' AND archived_at IS NULL AND history_revision = 6
                  AND course_id IS NOT NULL AND material_version_id IS NOT NULL AND section_id IS NULL
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_session
                WHERE origin_type = 'DIRECT' AND history_revision = 3
                  AND archived_at IS NOT NULL AND archive_reason = 'ATTACHMENT_UNAVAILABLE'
                  AND course_id IS NULL AND section_id IS NULL AND material_version_id IS NULL
                """, Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_session
                WHERE deleted_at IS NOT NULL OR origin_snapshot->>'type' <> origin_type
                """, Integer.class));

        assertEquals(7, jdbc.queryForObject("SELECT count(*) FROM public.qa_question_version", Integer.class));
        assertEquals(8, jdbc.queryForObject("SELECT count(*) FROM public.qa_answer_version", Integer.class));
        assertEquals(8, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_answer_version
                WHERE state = 'COMPLETED' AND failure_code IS NULL AND ended_at IS NOT NULL
                """, Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_answer_version
                WHERE state = 'FAILED' AND failure_code = 'QA_GENERATION_FAILED' AND ended_at IS NOT NULL
                """, Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_answer_version WHERE state IN ('QUEUED', 'RUNNING')
                """, Integer.class));
        assertEquals(46, jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_message", Integer.class));
        assertEquals(List.of("APPLICATION_CONTEXT=12", "ASSISTANT_OUTPUT=8", "EFFECTIVE_INPUT=5",
                "PLAN_OUTPUT=2", "QUESTION_VERSION=7", "SYSTEM_TEMPLATE=7", "TITLE_OUTPUT=5"),
                jdbc.queryForList("SELECT source || '=' || count(*) FROM public.qa_llm_message"
                        + " GROUP BY source ORDER BY source", String.class));
        assertEquals(8, jdbc.queryForObject("""
                SELECT count(*) FROM public.model_completion_receipt r
                JOIN public.model_attempt a ON a.task_id = r.task_id AND a.purpose = 'QA_GENERATION'
                JOIN public.qa_generation g ON g.id = r.generation_id AND g.answer_version_id = a.answer_version_id
                JOIN public.qa_stream_event e ON e.answer_version_id = g.answer_version_id AND e.event_type = 'completed'
                WHERE (e.payload->'contextUsage'->>'usedInputTokens')::bigint =
                    CASE WHEN g.effective_thinking_level = 'OFF' THEN a.total_tokens
                         ELSE a.total_tokens - a.reasoning_tokens END
                  AND g.stream_attempt_id = r.attempt_id AND g.committed_batch_no = r.final_batch_no
                  AND g.stream_producer_execution_epoch = r.producer_execution_epoch
                  AND a.tokens_in IS NOT NULL AND a.tokens_out IS NOT NULL AND a.outcome = 'SUCCEEDED'
                """, Integer.class));
        assertEquals(8, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_llm_message message
                JOIN public.qa_answer_version answer ON answer.id = message.answer_version_id
                WHERE message.message_id = message.answer_version_id
                  AND message.role = 'ASSISTANT' AND message.source = 'ASSISTANT_OUTPUT'
                  AND message.sealed_at IS NOT NULL
                  AND message.message_status = answer.state
                  AND message.answer_version_id = answer.id
                """, Integer.class));
        assertGenerations(jdbc, student);
        assertCourseEntryOwnership(jdbc);
    }

    private static void assertCourseEntryOwnership(JdbcTemplate jdbc) {
        assertEquals(List.of("field0@example.test", "field5@example.test"), jdbc.queryForList("""
                SELECT owner.email_normalized FROM public.qa_session session
                JOIN public.account owner ON owner.id = session.owner_id
                JOIN public.qa_generation generation ON generation.session_id = session.id
                    AND generation.actor_id = owner.id AND generation.answer_version_id = session.active_answer_id
                JOIN public.qa_question_activity activity ON activity.session_id = session.id
                    AND activity.actor_id = owner.id AND activity.question_version_id = generation.question_version_id
                LEFT JOIN public.student_question_projection projection ON projection.event_id = activity.event_id
                WHERE session.origin_type = 'COURSE' AND session.course_id = activity.course_id
                  AND session.history_revision = 2 AND session.archived_at IS NULL
                  AND session.section_id IS NULL AND session.material_version_id IS NULL
                  AND generation.state = 'COMPLETED' AND generation.access_level = activity.actor_role_snapshot
                  AND ((owner.email_normalized = 'field0@example.test' AND generation.access_level = 'TEACHER'
                          AND NOT activity.counts_as_student AND projection.event_id IS NULL)
                    OR (owner.email_normalized = 'field5@example.test' AND generation.access_level = 'STUDENT'
                          AND activity.counts_as_student AND projection.account_id = owner.id))
                ORDER BY owner.email_normalized
                """, String.class));
    }

    private void assertGenerations(JdbcTemplate jdbc, UUID student) {
        assertEquals(8, jdbc.queryForObject("SELECT count(*) FROM public.qa_generation", Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_generation WHERE state IN ('QUEUED', 'RUNNING')
                """, Integer.class));
        String version = jdbc.queryForObject("SELECT DISTINCT options_version FROM public.qa_generation", String.class);
        assertTrue(version.startsWith("qa-generation-options-v2:"));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_generation
                WHERE effective_query_rewrite_enabled AND effective_thinking_level = 'OFF'
                  AND requested_query_rewrite_enabled AND requested_thinking_level = 'OFF'
                """, Integer.class));
        assertEquals(6, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_generation
                WHERE stage = 'TERMINAL' AND ended_at IS NOT NULL
                  AND requested_query_rewrite_enabled = false AND requested_thinking_level IS NULL
                  AND effective_query_rewrite_enabled = false
                  AND effective_thinking_level = 'MEDIUM'
                  AND options_fingerprint = ?
                """, Integer.class, QaGenerationOptions.fingerprint(QaGenerationOptions.Request.defaults(),
                        new QaGenerationOptions.Effective(false, "MEDIUM"), version)));
        assertEquals(10, jdbc.queryForObject("SELECT count(*) FROM public.qa_generation_context", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM public.qa_generation_context WHERE question_version_id IS NULL AND answer_version_id IS NULL",
                Integer.class));
        assertEquals(6, jdbc.queryForObject("SELECT count(*) FROM public.qa_question_activity", Integer.class));
        assertEquals(4, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_question_activity
                WHERE actor_id = ? AND actor_role_snapshot = 'STUDENT' AND counts_as_student
                """, Integer.class, student));
        assertEquals(5, jdbc.queryForObject("SELECT count(*) FROM public.student_question_projection",
                Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.student_question_projection projection
                JOIN public.qa_question_activity activity ON activity.event_id = projection.event_id
                WHERE projection.session_id <> activity.session_id
                   OR projection.question_id <> activity.question_id
                   OR projection.account_id <> activity.actor_id
                """, Integer.class));

        assertCitationsAndAttachments(jdbc, student);
    }

    private void assertCitationsAndAttachments(JdbcTemplate jdbc, UUID student) {
        assertEquals(7, jdbc.queryForObject("SELECT count(*) FROM public.qa_citation", Integer.class));
        assertEquals(7, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_citation citation
                JOIN public.material_file file ON file.id = citation.material_file_id
                JOIN public.material_version version ON version.id = citation.material_version_id
                WHERE file.version_id = citation.material_version_id
                  AND version.material_id = citation.material_id
                  AND citation.ordinal IS NOT NULL
                  AND citation.file_name_snapshot IS NOT NULL
                """, Integer.class));
        assertEquals(6, jdbc.queryForObject("SELECT count(*) FROM public.qa_answer_basis", Integer.class));
        assertEquals(6, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_llm_message message
                JOIN public.qa_answer_version answer ON answer.id = message.answer_version_id
                WHERE answer.state = 'COMPLETED' AND position('[cite:' in message.content) > 0
                """, Integer.class));

        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM public.qa_attachment_object", Integer.class));
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM public.qa_attachment", Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment
                WHERE filename = ? AND expires_at = TIMESTAMPTZ '2099-01-01 00:00:00+00'
                """, Integer.class, DemoQaSeed.ATTACHMENT_PDF_FILENAME));
        assertNull(jdbc.queryForObject("""
                SELECT expires_at FROM public.qa_attachment WHERE filename = ?
                """, java.sql.Timestamp.class, DemoQaSeed.ATTACHMENT_IMAGE_FILENAME));
        assertEquals(4, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment_upload WHERE confirmed_attachment_id IS NOT NULL
                """, Integer.class));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment attachment
                JOIN public.qa_attachment_object object ON object.id = attachment.object_id
                WHERE object.object_state = 'CONFIRMED' AND object.checksum IS NOT NULL
                  AND object.size_bytes = attachment.size_bytes
                  AND attachment.object_missing_at IS NULL
                  AND (attachment.expires_at IS NULL OR attachment.expires_at > statement_timestamp())
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment attachment
                JOIN public.qa_attachment_object object ON object.id = attachment.object_id
                WHERE object.object_state = 'CONFIRMED' AND attachment.object_missing_at IS NULL
                  AND attachment.expires_at < statement_timestamp()
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment attachment
                JOIN public.qa_attachment_object object ON object.id = attachment.object_id
                WHERE object.object_state = 'DELETED' AND attachment.object_missing_at IS NOT NULL
                  AND (attachment.expires_at IS NULL OR attachment.expires_at > statement_timestamp())
                """, Integer.class));
        assertEquals(4, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_question_attachment
                """, Integer.class));
        assertEquals(4, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment_object
                WHERE immutable_key LIKE 'test/demo/qa/attachment/original/%'
                  AND checksum ~ '^[0-9a-f]{64}$'
                """, Integer.class));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment_extraction WHERE extraction_status = 'READY'
                """, Integer.class));
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment_text_segment
                JOIN public.qa_attachment_extraction extraction ON extraction.id = extraction_id
                WHERE extraction.extraction_status = 'READY'
                """, Integer.class) > 0);
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.qa_attachment_image
                WHERE kind = 'ORIGINAL' AND unit_ref = 'file=qa-demo-observation-chart.png'
                  AND media_type = 'image/png'
                """, Integer.class));

        assertFeedbackAndQuota(jdbc, student);
    }

    private void assertFeedbackAndQuota(JdbcTemplate jdbc, UUID student) {
        assertEquals(4, jdbc.queryForObject("""
                SELECT count(*) FROM public.feedback WHERE target_type IN ('ANSWER', 'CITATION')
                """, Integer.class));
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM public.qa_feedback_evidence", Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.feedback feedback
                JOIN public.qa_feedback_evidence evidence ON evidence.feedback_id = feedback.feedback_id
                WHERE feedback.target_type = 'ANSWER' AND feedback.feedback_type = 'ANSWER_ERROR'
                  AND feedback.feedback_stage = 'REPLIED' AND feedback.assignee_role = 'admin'
                  AND feedback.conclusion_need_revision = false
                  AND array_length(feedback.qa_citation_ids, 1) = 2
                  AND jsonb_array_length(evidence.citation_ids) = 2
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.feedback
                WHERE target_type = 'CITATION' AND feedback_type = 'CITATION_ISSUE'
                  AND feedback_stage = 'PENDING' AND assignee_id IS NULL
                  AND transfer_reason = 'ADMIN_QUEUE' AND initial_transfer_reason = 'ADMIN_QUEUE'
                """, Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.feedback
                WHERE target_type = 'CITATION' AND feedback_type = 'CITATION_ISSUE'
                  AND feedback_stage = 'IN_PROGRESS' AND assignee_role = 'admin'
                """, Integer.class));
        assertEquals(13, jdbc.queryForObject("""
                SELECT count(*) FROM public.feedback_event event
                JOIN public.feedback feedback ON feedback.feedback_id = event.feedback_id
                WHERE feedback.target_type IN ('ANSWER', 'CITATION')
                """, Integer.class));
        assertDisputedCourseAnswer(jdbc);

        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.account_llm_quota_state WHERE account_id = ?
                """, Integer.class, student));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM public.account_llm_quota_state state
                JOIN public.account_llm_quota_window w
                  ON w.window_id IN (state.seven_day_window_id, state.five_hour_window_id)
                WHERE state.account_id = ? AND w.account_id = state.account_id
                  AND w.window_start <= statement_timestamp()
                  AND w.window_end > statement_timestamp()
                  AND w.settled_cost > 0 AND w.settled_cost < w.cost_limit
                  AND w.reserved_cost = 0
                """, Integer.class, student));
        assertEquals(3, jdbc.queryForObject("""
                SELECT count(*) FROM public.account_llm_quota_window
                WHERE window_type = 'SEVEN_DAY' AND window_end - window_start = interval '168 hours'
                """, Integer.class));
        assertEquals(3, jdbc.queryForObject("""
                SELECT count(*) FROM public.account_llm_quota_window
                WHERE window_type = 'FIVE_HOUR' AND window_end - window_start = interval '5 hours'
                """, Integer.class));
        assertEquals(36, jdbc.queryForObject("""
                SELECT count(*) FROM public.account_llm_budget_reservation
                """, Integer.class));
        assertEquals(23, jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_call", Integer.class));
        assertDemoQuotaStates(jdbc);
    }

    private static void assertDisputedCourseAnswer(JdbcTemplate jdbc) {
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.feedback feedback
                JOIN public.account submitter ON submitter.id = feedback.submitter_id
                JOIN public.qa_feedback_evidence evidence ON evidence.feedback_id = feedback.feedback_id
                JOIN public.qa_session session ON session.id = evidence.session_id
                JOIN public.feedback_event event ON event.feedback_id = feedback.feedback_id
                  AND event.event_revision = feedback.feedback_revision
                WHERE submitter.email_normalized = 'field5@example.test' AND session.owner_id = submitter.id
                  AND feedback.target_type = 'ANSWER' AND session.active_answer_id = feedback.target_id
                  AND feedback.target_id = evidence.answer_version_id AND jsonb_array_length(evidence.citation_ids) = 1
                  AND feedback.feedback_stage = 'IN_PROGRESS' AND feedback.assignee_id IS NULL
                  AND feedback.transfer_reason = 'DISPUTE_ESCALATED' AND feedback.concluded_at IS NOT NULL
                  AND event.event_type = 'DISPUTED' AND event.actor_id = submitter.id AND event.event_note IS NOT NULL
                  AND event.from_stage = 'REPLIED' AND event.to_stage = feedback.feedback_stage
                  AND EXISTS (SELECT 1 FROM public.notification notification
                              JOIN public.notification_outbox intent ON intent.id = notification.outbox_id
                              JOIN public.account recipient ON recipient.id = notification.recipient_id
                              WHERE intent.subject_type = 'FEEDBACK' AND intent.subject_id = feedback.feedback_id
                                AND intent.event_type = 'FEEDBACK_DISPUTED' AND recipient.role = 'ADMIN')
                """, Integer.class));
    }

    private static void assertDemoQuotaStates(JdbcTemplate jdbc) {
        assertEquals(List.of("field0@example.test", "field5@example.test", "student@example.test"), jdbc.queryForList("""
                SELECT account.email_normalized
                FROM public.account account
                JOIN public.account_llm_quota_state state ON state.account_id = account.id
                JOIN public.account_llm_quota_consumption consumption ON consumption.id = account.id
                JOIN public.account_llm_quota_window weekly ON weekly.window_id = state.seven_day_window_id
                JOIN public.account_llm_quota_window short_window ON short_window.window_id = state.five_hour_window_id
                WHERE weekly.account_id = account.id AND short_window.account_id = account.id
                  AND weekly.reserved_cost = 0 AND short_window.reserved_cost = 0
                  AND state.last_used_at IS NOT NULL AND consumption.last_consumed_at IS NOT NULL
                  AND short_window.window_start = weekly.window_start
                  AND short_window.window_start <= statement_timestamp() AND short_window.window_end < weekly.window_end
                  AND weekly.window_end > statement_timestamp() AND short_window.window_end > statement_timestamp()
                  AND weekly.settled_cost = short_window.settled_cost
                  AND weekly.settled_cost = (SELECT sum(actual_cost) FROM public.model_attempt a
                        WHERE a.account_id = account.id)
                  AND short_window.settled_cost = (SELECT sum(cost_points) FROM public.account_llm_quota_usage u
                        WHERE u.window_id = short_window.window_id)
                ORDER BY account.email_normalized
                """, String.class));
    }

    private void assertReviewPreviousSnapshots(JdbcTemplate jdbc) {
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.course_review_request
                WHERE type = 'FIRST_PUBLISH' AND previous_snapshot_id IS NOT NULL
                """, Integer.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.course_review_request
                WHERE type <> 'FIRST_PUBLISH' AND previous_snapshot_id IS NULL
                """, Integer.class));
        UUID windCourse = jdbc.queryForObject("SELECT id FROM public.course WHERE name = ?", UUID.class,
                "风从哪里来：校园风场");
        UUID windFirstSnapshot = firstSnapshotFor(jdbc, windCourse);
        assertEquals(windFirstSnapshot, jdbc.queryForObject("""
                SELECT previous_snapshot_id FROM public.course_review_request
                WHERE course_id = ? AND type = 'REPUBLISH'
                """, UUID.class, windCourse));
        assertEquals("FIRST_PUBLISH", jdbc.queryForObject("""
                SELECT snapshot.event FROM public.course_review_request request
                JOIN public.course_snapshot snapshot ON snapshot.id = request.previous_snapshot_id
                WHERE request.course_id = ? AND request.type = 'REPUBLISH'
                """, String.class, windCourse));
        UUID mapCourse = jdbc.queryForObject("SELECT id FROM public.course WHERE name = ?", UUID.class,
                "地图上的十五分钟");
        UUID mapFirstSnapshot = firstSnapshotFor(jdbc, mapCourse);
        assertEquals(mapFirstSnapshot, jdbc.queryForObject("""
                SELECT previous_snapshot_id FROM public.course_review_request
                WHERE course_id = ? AND type = 'UPDATE_PUBLISH'
                """, UUID.class, mapCourse));
        assertEquals(mapFirstSnapshot, jdbc.queryForObject("""
                SELECT previous_snapshot_id FROM public.course_review_request
                WHERE course_id = ? AND type = 'OFFLINE'
                """, UUID.class, mapCourse));
    }

    private static UUID firstSnapshotFor(JdbcTemplate jdbc, UUID courseId) {
        return jdbc.queryForObject("""
                SELECT snapshot.id FROM public.course_snapshot snapshot
                WHERE snapshot.course_id = ? AND snapshot.event = 'FIRST_PUBLISH'
                """, UUID.class, courseId);
    }

    private void assertJointMainCourseSeed(JdbcTemplate jdbc) {
        UUID mainCourseId = jdbc.queryForObject("""
                SELECT id FROM public.course WHERE name = '城市热岛调查：从校园出发'
                """, UUID.class);
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM public.course_binding binding
                JOIN public.course_content content ON content.id = binding.content_id
                WHERE content.course_id = ? AND content.kind = 'DRAFT'
                """, Integer.class, mainCourseId) > 0);
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM public.course_section_reference reference
                JOIN public.course_content content ON content.id = reference.content_id
                WHERE content.course_id = ? AND content.kind = 'DRAFT'
                """, Integer.class, mainCourseId) > 0);
        UUID field0 = jdbc.queryForObject("""
                SELECT id FROM public.account WHERE email_normalized = 'field0@example.test'
                """, UUID.class);
        UUID dean = jdbc.queryForObject("""
                SELECT id FROM public.account WHERE email_normalized = 'dean@example.test'
                """, UUID.class);
        var review = jdbc.queryForMap("""
                SELECT request.id, request.applicant_id, request.reviewer_id, request.status,
                       request.candidate_content_id, request.publication_content_id
                FROM public.course_review_request request
                WHERE request.course_id = ? AND request.type = 'FIRST_PUBLISH'
                """, mainCourseId);
        assertEquals("APPROVED", review.get("status"));
        assertEquals(field0, review.get("applicant_id"));
        assertEquals(dean, review.get("reviewer_id"));
        assertEquals(review.get("candidate_content_id"), review.get("publication_content_id"));
        UUID requestId = (UUID) review.get("id");
        assertEquals(7, jdbc.queryForObject("""
                SELECT count(*) FROM public.course_review_material material
                JOIN public.material_version version ON version.id = material.material_version_id
                JOIN public.material_review review ON review.version_id = version.id
                WHERE material.review_request_id = ? AND version.joint_review_request_id = material.review_request_id
                  AND version.version_status = 'APPROVED_PENDING_PUBLICATION'
                  AND review.review_decision = 'APPROVED' AND review.reviewer_id = ? AND review.reason IS NULL
                  AND version.index_input_digest IS NOT NULL AND version.file_set_fingerprint IS NOT NULL
                """, Integer.class, requestId, dean));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.search_index_attempt attempt
                JOIN public.course_publication publication ON publication.course_id = attempt.subject_id
                WHERE attempt.kind = 'COURSE' AND publication.course_id = ?
                """, Integer.class, mainCourseId));
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM public.search_index_attempt attempt
                JOIN public.course_review_material material ON material.material_id = attempt.subject_id
                WHERE attempt.kind = 'MATERIAL' AND material.review_request_id = ?
                """, Integer.class, requestId));
        assertEquals(7, jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox outbox
                JOIN public.course_review_material material ON material.material_id = outbox.source_id
                WHERE material.review_request_id = ? AND outbox.routing_key = 'qa.index.write'
                  AND outbox.publish_state = 'PENDING'
                """, Integer.class, requestId));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox
                WHERE source_id = ? AND routing_key = 'course.search' AND publish_state = 'PENDING'
                """, Integer.class, mainCourseId));
    }

    private void assertAsyncRuntimeInitialization(Path production, JdbcTemplate jdbc) throws Exception {
        var runtimeSettings = DatabaseSettings.load(production, Map.of());
        assertTrue(AsyncRuntimeInitializer.initialize(runtimeSettings));
        UUID epoch = jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
        assertEquals(4, epoch.version());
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
        assertThrows(UncheckedIOException.class, () -> runDemoSeed(production));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.material", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.material_extraction", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class));
        Files.delete(outputDirectory);

        String operator = "operator@example.test";
        var notified = new CountDownLatch(1);
        try (var listener = new PostgresNotificationListener(settings.dataSource(),
                Map.of(PostgresNotificationChannels.ADMIN_INVITATION, notified::countDown))) {
            listener.start();
            assertTrue(listener.awaitReady(Duration.ofSeconds(5)));
            assertEquals("Administrator invitation queued", Maintenance.run(
                    accountInviteArgs(production, " Operator@example.test "), Map.of()));
            assertTrue(notified.await(5, TimeUnit.SECONDS));
        }
        assertEquals("Administrator invitation already pending", Maintenance.run(
                accountInviteArgs(production, operator), Map.of()));
        var invitation = jdbc.queryForMap("""
                SELECT role, invitation_status, inviter_account_id, initial_delivery_queued_at,
                    expires_at - created_at = interval '24 hours' AS full_lifetime
                FROM public.account_invitation WHERE email_normalized = ?
                """, operator);
        assertEquals("ADMIN", invitation.get("role"));
        assertEquals("PENDING", invitation.get("invitation_status"));
        assertNull(invitation.get("inviter_account_id"));
        assertNull(invitation.get("initial_delivery_queued_at"));
        assertEquals(Boolean.TRUE, invitation.get("full_lifetime"));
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
        assertEquals(List.of("ADMIN", "STUDENT"), jdbc.queryForList("""
                SELECT role FROM public.account WHERE email_normalized IN (?, ?) ORDER BY role
                """, String.class, "admin@example.test", "student@example.test"));
        assertEquals(AccountSetup.AdminInvitationResult.ALREADY_ACTIVE,
                AccountSetup.inviteAdministrator(settings, "admin@example.test"));
        assertThrows(IllegalArgumentException.class, () -> AccountSetup.inviteAdministrator(
                settings, "student@example.test"));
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
        String prefix = "Demo accounts inserted: 15; credential manifest: ";
        assertTrue(result.startsWith(prefix));
        Path manifest = Path.of(result.substring(prefix.length()));
        assertEquals(output, manifest.getParent());
        var accounts = JsonMapper.builder().build().readTree(Files.readString(manifest)).required("accounts");
        assertEquals(15, accounts.size());
        String first = accounts.get(0).required("password").asText();
        String second = accounts.get(1).required("password").asText();
        assertFalse(first.equals(second));
        for (var account : accounts.valueStream().toList()) {
            String email = account.required("email").asText();
            String password = account.required("password").asText();
            assertFalse(result.contains(password));
            assertTrue(AccountPasswordHash.matches(password.toCharArray(), jdbc.queryForObject(
                    "SELECT password_hash FROM public.account WHERE email_normalized = ?", String.class, email)));
        }
        if (Files.getFileStore(manifest).supportsFileAttributeView("posix")) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(manifest));
        }
        var expiryBefore = jdbc.queryForList("SELECT id, expires_at FROM public.qa_attachment ORDER BY id");
        List<Map<String, Object>> snapshotsBefore = List.of(
                countByState(jdbc, "public.material_extraction", "extraction_status"),
                countByState(jdbc, "public.material_extraction_block", "unit_type"),
                countByState(jdbc, "public.async_outbox", "routing_key"),
                countByState(jdbc, "public.search_index_attempt", "kind"),
                qaSeedSnapshot(jdbc));
        assertEquals("No new demo accounts; existing credentials unchanged", runDemoSeed(production));
        assertEquals(expiryBefore, jdbc.queryForList("SELECT id, expires_at FROM public.qa_attachment ORDER BY id"));
        assertEquals(snapshotsBefore, List.of(
                countByState(jdbc, "public.material_extraction", "extraction_status"),
                countByState(jdbc, "public.material_extraction_block", "unit_type"),
                countByState(jdbc, "public.async_outbox", "routing_key"),
                countByState(jdbc, "public.search_index_attempt", "kind"),
                qaSeedSnapshot(jdbc)));
        try (var files = Files.list(manifest.getParent())) {
            assertEquals(List.of(manifest), files.toList());
        }
    }

    private void assertFailedSeedRollsBack(JdbcTemplate owner, Path file) throws Exception {
        owner.execute("""
                CREATE OR REPLACE FUNCTION public.project2_test_fail_notify() RETURNS trigger AS $$
                BEGIN
                    RAISE EXCEPTION 'interrupted demo seed';
                END;
                $$ LANGUAGE plpgsql
                """);
        owner.execute("""
                CREATE TRIGGER project2_test_fail_notify BEFORE INSERT ON public.notification_outbox
                FOR EACH ROW EXECUTE FUNCTION public.project2_test_fail_notify()
                """);
        try {
            assertThrows(RuntimeException.class, () -> Maintenance.run(new String[]{"db", "seed",
                    "--env-file=" + file, "--output-dir=" + directory.resolve("rollback")}, Map.of()));
        } finally {
            owner.execute("DROP TRIGGER IF EXISTS project2_test_fail_notify ON public.notification_outbox");
            owner.execute("DROP FUNCTION IF EXISTS public.project2_test_fail_notify()");
        }
        for (String table : List.of("account", "course", "course_content", "course_review_request",
                "course_review_material", "course_publication", "material", "material_version", "material_review",
                "material_extraction", "async_outbox", "search_index_attempt", "notification_outbox",
                "notification", "qa_session", "qa_question_version", "qa_answer_version",
                "qa_question_attachment", "qa_question_activity", "qa_feedback_evidence", "qa_generation",
                "qa_generation_context", "qa_llm_message", "qa_citation", "qa_answer_basis",
                "qa_attachment_object", "qa_attachment", "qa_attachment_upload", "qa_attachment_extraction",
                "qa_attachment_text_segment", "qa_attachment_image", "feedback", "feedback_event",
                "student_question_projection", "account_llm_quota_state", "account_llm_quota_window")) {
            assertEquals(0, owner.queryForObject("SELECT count(*) FROM public." + table, Integer.class),
                    "A failed seed must roll back " + table);
        }
        Path rollback = directory.resolve("rollback");
        if (Files.exists(rollback)) {
            try (var files = Files.list(rollback)) {
                assertEquals(0, files.count());
            }
        }
    }

    private static Map<String, Object> countByState(JdbcTemplate jdbc, String table, String column) {
        var counts = new java.util.TreeMap<String, Object>();
        for (var row : jdbc.queryForList("SELECT " + column + " AS state, count(*) AS total FROM " + table
                + " GROUP BY " + column)) {
            counts.put(String.valueOf(row.get("state")), row.get("total"));
        }
        return counts;
    }

    private static Map<String, Object> qaSeedSnapshot(JdbcTemplate jdbc) {
        var counts = new java.util.TreeMap<String, Object>();
        for (String table : List.of("qa_session", "qa_question_version", "qa_answer_version",
                "qa_llm_message", "qa_generation", "qa_generation_context", "qa_question_activity",
                "student_question_projection", "qa_citation", "qa_answer_basis", "qa_attachment_object",
                "qa_attachment", "qa_attachment_upload", "qa_attachment_extraction",
                "qa_attachment_text_segment", "qa_attachment_image", "qa_question_attachment",
                "qa_feedback_evidence", "feedback", "feedback_event", "notification_outbox",
                "notification", "account_llm_quota_state", "account_llm_quota_window")) {
            counts.put(table, jdbc.queryForObject("SELECT count(*) FROM public." + table, Integer.class));
        }
        return counts;
    }

    private static String runDemoSeed(Path file) throws Exception {
        return Maintenance.run(new String[]{"db", "seed", "--env-file=" + file},
                Map.of());
    }

    private Path writeProductionEnv(DatabaseSettings settings) throws Exception {
        var properties = new Properties();
        properties.setProperty("APP_ENV", "prod");
        properties.setProperty("RABBITMQ_TOPOLOGY_VERSION", "sk03-test");
        properties.setProperty("DATABASE_URL", settings.url());
        properties.setProperty("DATABASE_USERNAME", settings.username());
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
            assertThrows(FlywayValidateException.class, () -> execute("migrate", file));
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

    private String execute(String command, Path file) throws Exception {
        return Maintenance.run(new String[]{"db", command, "--env-file=" + file}, Map.of());
    }
}
