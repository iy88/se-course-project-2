package io.github.iy88.project2.qa.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaGenerationOptions;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PostgreSQL execution checks for the consolidated baseline on a disposable database. Requires a real
 * PostgreSQL 18 admin connection via -Dit.dbInitEnvFile; no external network or model call.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaKContractMigrationIT {
    private static final String DIGEST = "a".repeat(64);
    private static final String DEFAULT_OPTIONS_FINGERPRINT =
            QaGenerationOptions.resolve(null, QaGenerationOptions.Policy.dashScopeVerified()).fingerprint();
    private static final String INSERT_STREAM_BATCH = """
            INSERT INTO public.qa_stream_batch
                (generation_id, attempt_id, producer_execution_epoch, batch_no, payload_hash, committed_at)
            VALUES (?, ?, ?, ?, 'hash', ?)
            """;
    private static final String INSERT_FEEDBACK_EVIDENCE = """
            INSERT INTO public.qa_feedback_evidence
                (feedback_id, session_id, question_version_id, answer_version_id, citation_ids)
            VALUES (?, ?, ?, ?, CAST(? AS jsonb))
            """;
    private static final String INSERT_QUESTION_ATTACHMENT = """
            INSERT INTO public.qa_question_attachment (session_id, question_version_id, attachment_id, ordinal)
            VALUES (?, ?, ?, ?)
            """;
    private static final String INSERT_GENERATION = """
            INSERT INTO public.qa_generation
                (id, session_id, question_version_id, answer_version_id, actor_id, access_level,
                 request_id, payload_hash, state, stage, generation_deadline, accepted_at,
                 stream_attempt_id, stream_producer_execution_epoch,
                 requested_query_rewrite_enabled, effective_query_rewrite_enabled,
                 effective_thinking_level, options_version, options_fingerprint)
            VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, 'hash', 'QUEUED', 'ACCEPTED', ?, ?, ?, 1,
                    false, false, 'MEDIUM', 'qa-generation-options-v2', ?)
            """;

    private JdbcTemplate adminJdbc;
    private String database;
    private PGSimpleDataSource source;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws Exception {
        AdminSettings admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_k_i03_trace_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        source = admin.source(database);
        jdbc = new JdbcTemplate(source);
    }

    @AfterEach
    void tearDown() {
        if (adminJdbc != null && database != null) {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void packagedDiagnosticsRunAgainstMigratedPostgresInAReadOnlyTransaction() throws Exception {
        migrate();
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            for (String name : List.of("qa_integrity_inventory.sql", "qa_read_only_consistency.sql")) {
                String sql = new ClassPathResource("db/diagnostics/" + name).getContentAsString(StandardCharsets.UTF_8);
                assertThat(statement.execute(sql)).as(name).isTrue();
                try (var checks = statement.getResultSet()) {
                    assertThat(checks.next()).as(name).isTrue();
                    do {
                        assertThat(checks.getLong("violations")).as(checks.getString("check_name")).isZero();
                    } while (checks.next());
                }
                while (statement.getMoreResults()) {
                    statement.getResultSet().close();
                }
                assertThat(statement.getUpdateCount()).as(name).isEqualTo(-1);
            }
            connection.rollback();
        }
    }

    @Test
    void freshBaselineIncludesRenewableLeasesAndFencesInvalidMailOutcomes() {
        migrate();
        migrate();
        assertThat(jdbc.queryForList("""
                SELECT table_name FROM information_schema.columns
                WHERE table_schema = 'public' AND data_type = 'timestamp with time zone' AND is_nullable = 'YES'
                  AND (table_name, column_name) IN (
                      ('material_extraction', 'lease_heartbeat_at'), ('qa_attachment_extraction', 'lease_heartbeat_at'),
                      ('model_attempt', 'lease_expires_at'), ('qa_generation', 'intake_deadline'))
                """, String.class)).containsExactlyInAnyOrder("material_extraction", "qa_attachment_extraction",
                        "model_attempt", "qa_generation");
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes WHERE schemaname = 'public'
                  AND tablename = 'qa_attachment_extraction' AND indexname = 'ix_qa_attachment_live_epoch'
                """, String.class)).contains("(execution_epoch)", "WHERE", "EXTRACTING");

        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.account_email_verification
                    (id, email_normalized, purpose, operation_scope, code_digest, expires_at, next_delivery_at)
                VALUES (?, 'fixture@example.test', 'REGISTER', 'scope', 'fixture', now() + interval '1 hour', now())
                """, id);
        String update = "UPDATE public.account_email_verification SET delivery_outcome = ? WHERE id = ?";
        for (String outcome : List.of("SENDING", "NOT_SENT", "REJECTED", "UNKNOWN", "ACCEPTED")) {
            assertThat(jdbc.update(update, outcome, id)).isOne();
        }
        assertThatThrownBy(() -> jdbc.update(update, "INVALID", id))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void freshDatabaseEnforcesFrozenTraceSchemaStreamLinksAndRoles() {
        migrate();
        assertThat(jdbc.queryForObject("""
                SELECT to_regclass('public.async_outbox_route_due') IS NOT NULL
                    AND to_regclass('public.async_outbox_due') IS NULL
                    AND to_regclass('public.semantic_corpus') IS NOT NULL
                    AND to_regclass('public.qa_recovery_tombstone') IS NOT NULL
                    AND to_regclass('public.qa_recovery_checkpoint') IS NOT NULL
                    AND to_regclass('project2_maintenance.task_redrive') IS NOT NULL
                    AND public.recovery_system_id() = (SELECT system_identifier::text FROM pg_control_system())
                """, Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM public.flyway_schema_history WHERE success AND version IN ('2','6','10')",
                Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("""
                SELECT to_regclass('public.qa_answer_part') IS NULL
                   AND to_regclass('public.qa_part_citation') IS NULL
                   AND to_regprocedure('public.qa_part_citation_same_answer()') IS NULL
                """, Boolean.class)).isTrue();

        Fixture fixture = seedParents();
        Instant now = Instant.now();
        TraceMessages messages = seedTraceMessages(fixture, now);
        assertCallInputConstraints(fixture, now, messages);
        assertAttemptBindingConstraints(fixture, now, messages);
        assertStreamingMessageConstraints(fixture, now, messages.output());
        assertStreamAndReceiptConstraints(fixture, now);
        assertQuotaResetEventRejected(now);
    }

    private TraceMessages seedTraceMessages(Fixture fixture, Instant now) {
        UUID systemMessage = UUID.randomUUID();
        UUID userMessage = UUID.randomUUID();
        UUID outputMessage = UUID.randomUUID();
        UUID planMessage = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source, source_version_id, sealed_at)
                VALUES (?, 'SYSTEM', 'COMPLETED', 'system prompt', 'SYSTEM_TEMPLATE', NULL, ?)
                """, systemMessage, Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source, source_version_id, sealed_at)
                VALUES (?, 'USER', 'COMPLETED', 'question', 'QUESTION_VERSION', ?, ?)
                """, userMessage, fixture.questionVersionId(), Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, thinking, answer_version_id, source)
                VALUES (?, 'ASSISTANT', 'PREPARING', '', NULL, ?, 'ASSISTANT_OUTPUT')
                """, outputMessage, fixture.answerVersionId());
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source)
                VALUES (?, 'ASSISTANT', 'PREPARING', '', 'PLAN_OUTPUT')
                """, planMessage);
        assertThat(jdbc.queryForObject(
                "SELECT thinking IS NULL FROM public.qa_llm_message WHERE message_id = ?",
                Boolean.class, outputMessage)).isTrue();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source, sealed_at)
                VALUES (?, 'ASSISTANT', 'PREPARING', 'data:image/png;base64,AAAA', 'PLAN_OUTPUT', NULL)
                """, UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source)
                VALUES (?, 'ASSISTANT', 'PREPARING', '', 'UNKNOWN_SOURCE')
                """, UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source, sealed_at)
                VALUES (?, 'USER', 'COMPLETED', 'question', 'QUESTION_VERSION', NULL)
                """, UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        return new TraceMessages(systemMessage, userMessage, outputMessage, planMessage);
    }

    private void assertCallInputConstraints(Fixture fixture, Instant now, TraceMessages messages) {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id, output_status,
                     output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'PARTIAL', ?)
                """, fixture.streamAttemptId(), fixture.generationId(), messages.output(),
                Timestamp.from(now))).isInstanceOf(DataAccessException.class);

        jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id, output_status,
                     output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'PARTIAL', ?)
                """, fixture.callId(), fixture.generationId(), messages.output(), Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_llm_call_input (call_id, ordinal, message_id)
                VALUES (?, 0, ?), (?, 1, ?)
                """, fixture.callId(), messages.system(), fixture.callId(), messages.user());
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call_input (call_id, ordinal, message_id)
                VALUES (?, 1, ?)
                """, fixture.callId(), UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call_input (call_id, ordinal, message_id)
                VALUES (?, 2, ?)
                """, fixture.callId(), messages.system())).isInstanceOf(DataAccessException.class);

        UUID objectId = UUID.randomUUID();
        UUID attachmentId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_attachment_object
                    (id, immutable_key, media_type, size_bytes, checksum, object_state, created_at)
                VALUES (?, ?, 'image/png', 4, 'abcd', 'CONFIRMED', ?)
                """, objectId, "qa/attachment/k-it-" + objectId, Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_attachment
                    (id, session_id, object_id, filename, media_type, size_bytes, stored_at, expires_at)
                VALUES (?, ?, ?, 'image.png', 'image/png', 4, ?, ?)
                """, attachmentId, fixture.sessionId(), objectId, Timestamp.from(now),
                Timestamp.from(now.plusSeconds(3600)));
        jdbc.update("""
                INSERT INTO public.qa_llm_call_input_object
                    (call_id, input_ordinal, message_id, object_ordinal, content_offset,
                     object_domain, object_id, qa_attachment_object_id, attachment_id, channel)
                VALUES (?, 1, ?, 0, 0, 'QA_ATTACHMENT_ORIGINAL', ?, ?, ?, 'CONTENT')
                """, fixture.callId(), messages.user(), objectId, objectId, attachmentId);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call_input_object
                    (call_id, input_ordinal, message_id, object_ordinal, content_offset,
                     object_domain, object_id, qa_attachment_object_id, attachment_id, channel)
                VALUES (?, 1, ?, 1, 100, 'QA_ATTACHMENT_ORIGINAL', ?, ?, ?, 'CONTENT')
                """, fixture.callId(), messages.user(), objectId, objectId, attachmentId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call_input_object
                    (call_id, input_ordinal, message_id, object_ordinal, content_offset,
                     object_domain, object_id, material_object_id, material_version_id, material_file_id)
                VALUES (?, 1, ?, 2, 0, 'MATERIAL_FILE', ?, NULL, NULL, NULL)
                """, fixture.callId(), messages.user(), UUID.randomUUID())).isInstanceOf(DataAccessException.class);
    }

    private void assertAttemptBindingConstraints(Fixture fixture, Instant now,
            TraceMessages messages) {
        UUID secondCall = UUID.randomUUID();
        seedAttempt(secondCall, fixture.taskId(), fixture.itemId(), fixture.answerVersionId(),
                "SENT", now);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id, output_status,
                     output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'PARTIAL', ?)
                """, secondCall, fixture.generationId(), messages.output(), Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class);

        UUID unsentCall = UUID.randomUUID();
        seedAttempt(unsentCall, null, null, null, "AUTHORIZED", null);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id, output_status,
                     output_bound_at)
                VALUES (?, ?, 'PLAN', 'SENT', ?, 'PARTIAL', ?)
                """, unsentCall, fixture.generationId(), messages.plan(), Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class);
    }

    private void assertStreamingMessageConstraints(Fixture fixture, Instant now, UUID outputMessage) {
        jdbc.update("""
                UPDATE public.qa_llm_message SET message_status = 'STREAMING',
                    updated_at = GREATEST(clock_timestamp(), updated_at + interval '1 millisecond')
                WHERE message_id = ?
                """, outputMessage);
        jdbc.update("""
                UPDATE public.qa_llm_message SET thinking = '思考',
                    updated_at = GREATEST(clock_timestamp(), updated_at + interval '1 millisecond')
                WHERE message_id = ?
                """, outputMessage);
        jdbc.update("""
                UPDATE public.qa_llm_message SET content = 'answer',
                    updated_at = GREATEST(clock_timestamp(), updated_at + interval '1 millisecond')
                WHERE message_id = ?
                """, outputMessage);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET content = '' WHERE message_id = ?", outputMessage))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET thinking = NULL WHERE message_id = ?", outputMessage))
                .isInstanceOf(DataAccessException.class);
        jdbc.update("""
                UPDATE public.qa_llm_message
                SET content = 'answer [cite:1]', thinking = '思考片段',
                    message_status = 'COMPLETED', sealed_at = ?,
                    updated_at = GREATEST(clock_timestamp(), updated_at + interval '1 millisecond')
                WHERE message_id = ?
                """, Timestamp.from(now.plusMillis(4)), outputMessage);
        jdbc.update("""
                UPDATE public.qa_llm_call
                SET output_status = 'COMPLETE', updated_at = clock_timestamp()
                WHERE call_id = ?
                """, fixture.callId());
        jdbc.update("""
                UPDATE public.qa_llm_call
                SET call_status = 'SUCCEEDED', updated_at = clock_timestamp()
                WHERE call_id = ?
                """, fixture.callId());
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_call SET call_status = 'FAILED' WHERE call_id = ?", fixture.callId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET content = 'changed' WHERE message_id = ?", outputMessage))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM public.qa_llm_message WHERE message_id = ?", outputMessage))
                .isInstanceOf(DataAccessException.class);
    }

    private void assertStreamAndReceiptConstraints(Fixture fixture, Instant now) {
        String validDelta = "{\"answerVersionId\":\"" + fixture.answerVersionId()
                + "\",\"channel\":\"THINKING\",\"textAppend\":\"思考\"}";
        jdbc.update("""
                INSERT INTO public.qa_stream_event
                    (session_id, seq, event_type, answer_version_id, payload, created_at)
                VALUES (?, 1, 'delta', ?, CAST(? AS jsonb), ?)
                """, fixture.sessionId(), fixture.answerVersionId(), validDelta, Timestamp.from(now));
        List<String> invalidDeltas = List.of(
                validDelta.replace("THINKING", "OTHER"),
                validDelta.replace("\"THINKING\"", "null"),
                validDelta.replace("\"" + fixture.answerVersionId() + "\"", "null"),
                validDelta.replace("\"思考\"", "null"),
                validDelta.replace("\"思考\"", "42"),
                validDelta.replace("\"思考\"", "\"\""),
                validDelta.replace("}", ",\"markdownAppend\":\"old\"}"));
        for (String payload : invalidDeltas) {
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO public.qa_stream_event
                        (session_id, seq, event_type, answer_version_id, payload, created_at)
                    VALUES (?, 2, 'delta', ?, CAST(? AS jsonb), ?)
                    """, fixture.sessionId(), fixture.answerVersionId(), payload, Timestamp.from(now)))
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("qa_stream_event_delta_contract");
        }

        jdbc.update(INSERT_STREAM_BATCH, fixture.generationId(), fixture.streamAttemptId(), 1, 1,
                Timestamp.from(now));
        assertThatThrownBy(() -> jdbc.update(INSERT_STREAM_BATCH, fixture.generationId(), fixture.callId(), 1, 2,
                Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("qa_stream_batch_stream_attempt_mismatch");
        jdbc.update("""
                INSERT INTO public.model_completion_receipt
                    (task_id, generation_id, attempt_id, producer_execution_epoch, final_batch_no)
                VALUES (?, ?, ?, 1, 1)
                """, fixture.taskId(), fixture.generationId(), fixture.streamAttemptId());
        UUID secondTask = UUID.randomUUID();
        seedTask(secondTask);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.model_completion_receipt
                    (task_id, generation_id, attempt_id, producer_execution_epoch, final_batch_no)
                VALUES (?, ?, ?, 1, 1)
                """, secondTask, fixture.generationId(), fixture.callId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.model_completion_receipt
                    (task_id, generation_id, attempt_id, producer_execution_epoch, final_batch_no)
                VALUES (?, ?, ?, 1, 1)
                """, UUID.randomUUID(), fixture.generationId(), fixture.streamAttemptId()))
                .isInstanceOf(DataAccessException.class);
        jdbc.update("""
                INSERT INTO public.model_completion_receipt
                    (task_id, generation_id, attempt_id, producer_execution_epoch, final_batch_no)
                VALUES (?, ?, ?, 1, 0)
                """, secondTask, UUID.randomUUID(), UUID.randomUUID());
    }

    private void assertQuotaResetEventRejected(Instant now) {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, reason, occurred_at, batch_id)
                VALUES (?, 'SELECTED', ?, 1, 2, 1, 2, 'bad', ?, NULL)
                """, UUID.randomUUID(), UUID.randomUUID(), Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void currentMessagesCitationsAndScopedGuardsStayConsistent() {
        migrate();
        Instant now = Instant.now();
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        UUID message = UUID.randomUUID();
        UUID citation = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID materialVersion = UUID.randomUUID();
        UUID materialFile = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}'::jsonb)
                """, session, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO public.qa_question_version
                    (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'current question')""", question, session, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO public.qa_answer_version
                    (id, session_id, question_version_id, version_no, state, ended_at)
                VALUES (?, ?, ?, 1, 'COMPLETED', ?)""", answer, session, question,
                Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, thinking, answer_version_id,
                     source, sealed_at)
                VALUES (?, 'ASSISTANT', 'COMPLETED', 'current answer', 'current thinking', ?,
                        'ASSISTANT_OUTPUT', ?)
                """, message, answer, Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_citation
                    (citation_id, answer_version_id, material_id, material_version_id,
                     material_file_id, title_snapshot, file_name_snapshot, course_title_snapshot,
                     locator_snapshot, ordinal)
                VALUES (?, ?, ?, ?, ?, '资料', 'a.pdf', '课程', '[{"page":1}]'::jsonb, 0)
                """, citation, answer, material, materialVersion, materialFile);
        jdbc.update("""
                INSERT INTO public.qa_answer_basis
                    (answer_version_id, material_version_id, material_id)
                VALUES (?, ?, ?)
                """, answer, materialVersion, material);
        assertThat(jdbc.queryForObject(
                "SELECT content FROM public.qa_llm_message WHERE answer_version_id = ?",
                String.class, answer)).isEqualTo("current answer");
        assertThat(jdbc.queryForObject(
                "SELECT thinking FROM public.qa_llm_message WHERE answer_version_id = ?",
                String.class, answer)).isEqualTo("current thinking");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM public.qa_citation WHERE answer_version_id = ?",
                Integer.class, answer)).isOne();
        assertThat(jdbc.queryForObject(
                "SELECT material_id FROM public.qa_answer_basis WHERE answer_version_id = ?",
                UUID.class, answer)).isEqualTo(material);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_citation
                    (citation_id, answer_version_id, material_id, material_version_id,
                     material_file_id, title_snapshot, file_name_snapshot, locator_snapshot, ordinal)
                VALUES (?, ?, ?, ?, ?, '资料', 'b.pdf', '[]'::jsonb, 0)
                """, UUID.randomUUID(), answer, material, materialVersion, materialFile))
                .isInstanceOf(DataAccessException.class);
        jdbc.update("""
                INSERT INTO public.qa_citation
                    (citation_id, answer_version_id, material_id, material_version_id,
                     material_file_id, title_snapshot, file_name_snapshot, locator_snapshot, ordinal)
                VALUES (?, ?, ?, ?, ?, '资料', 'b.pdf', '[]'::jsonb, 7)
                """, UUID.randomUUID(), answer, material, materialVersion, materialFile);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_citation
                    (citation_id, answer_version_id, material_id, material_version_id,
                     material_file_id, title_snapshot, file_name_snapshot, locator_snapshot)
                VALUES (?, ?, ?, ?, ?, '资料', 'b.pdf', '[]'::jsonb)
                """, UUID.randomUUID(), answer, material, materialVersion, materialFile))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("ordinal");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_answer_basis (answer_version_id, material_version_id)
                VALUES (?, ?)
                """, answer, UUID.randomUUID()))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("material_id");
        assertScopedEvidenceAndEvents(now, session, question, answer, citation, material);
    }

    private void assertScopedEvidenceAndEvents(Instant now, UUID session, UUID question, UUID answer,
            UUID citation, UUID material) {
        UUID evidence = UUID.randomUUID();
        jdbc.update(INSERT_FEEDBACK_EVIDENCE, evidence, session, question, answer, "[\"" + citation + "\"]");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM public.qa_feedback_evidence WHERE feedback_id = ?",
                Integer.class, evidence)).isOne();
        for (String wrongCitation : List.of("[\"" + UUID.randomUUID() + "\"]", "[\"invalid\"]", "[null]", "[42]")) {
            assertThatThrownBy(() -> jdbc.update(INSERT_FEEDBACK_EVIDENCE,
                    UUID.randomUUID(), session, question, answer, wrongCitation))
                    .isInstanceOf(DataAccessException.class);
        }
        assertThatThrownBy(() -> jdbc.update("DELETE FROM public.qa_citation WHERE citation_id = ?", citation))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("retained by feedback evidence");
        UUID feedback = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.feedback
                    (feedback_id, submitter_id, target_type, target_id, target_label, feedback_type,
                     feedback_description, feedback_stage, feedback_revision, evidence_fingerprint,
                     initial_transfer_reason, qa_question_version_id, qa_answer_version_id,
                     qa_citation_ids, qa_material_ids, submitted_at, updated_at)
                VALUES (?, ?, 'ANSWER', ?, '回答', 'ANSWER_ERROR', '答案错误', 'PENDING', 1, ?,
                        'current fixture', ?, ?, ARRAY[?]::uuid[], ARRAY[?]::uuid[], ?, ?)
                """, feedback, UUID.randomUUID(), answer, DIGEST, question, answer,
                citation, material, Timestamp.from(now), Timestamp.from(now));
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM public.feedback WHERE feedback_id = ?",
                Integer.class, feedback)).isOne();
        UUID otherSession = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}'::jsonb)
                """, otherSession, UUID.randomUUID());
        UUID otherQuestion = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_question_version
                    (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'other session question')""", otherQuestion, otherSession,
                UUID.randomUUID());
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.feedback
                    (feedback_id, submitter_id, target_type, target_id, target_label, feedback_type,
                     feedback_description, feedback_stage, feedback_revision, evidence_fingerprint,
                     initial_transfer_reason, qa_question_version_id, qa_answer_version_id,
                     qa_citation_ids, qa_material_ids, submitted_at, updated_at)
                VALUES (?, ?, 'ANSWER', ?, '回答', 'ANSWER_ERROR', '答案错误', 'PENDING', 1, ?,
                        'cross session fixture', ?, ?, ARRAY[?]::uuid[], ARRAY[?]::uuid[], ?, ?)
                """, UUID.randomUUID(), UUID.randomUUID(), answer, DIGEST, otherQuestion, answer,
                citation, material, Timestamp.from(now), Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class);
        jdbc.update("""
                INSERT INTO public.qa_stream_event
                    (session_id, seq, event_type, answer_version_id, payload, created_at)
                VALUES (?, 1, 'delta', ?, CAST(? AS jsonb), ?)
                """, session, answer, "{\"answerVersionId\":\"" + answer
                + "\",\"channel\":\"CONTENT\",\"textAppend\":\"current\"}",
                Timestamp.from(now));
        assertThat(jdbc.queryForObject(
                "SELECT payload->>'channel' FROM public.qa_stream_event "
                        + "WHERE session_id = ? AND seq = 1",
                String.class, session)).isEqualTo("CONTENT");
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE public.qa_stream_event SET payload = CAST(? AS jsonb)
                WHERE session_id = ? AND seq = 1
                """, "{\"answerVersionId\":\"" + answer + "\",\"channel\":\"BAD\","
                + "\"textAppend\":\"x\"}", session)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_stream_event
                    (session_id, seq, event_type, answer_version_id, payload, created_at)
                VALUES (?, 2, 'delta', ?, CAST(? AS jsonb), ?)
                """, session, answer, "{\"answerVersionId\":\"" + answer
                + "\",\"textAppend\":\"missing channel\"}", Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void qaOwnedRowsRequireRealParentsAndTheExactQuestionAnswerPair() {
        migrate();
        Instant now = Instant.now();
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        seedQuestion(session, question);
        seedAnswer(session, question, answer);
        UUID otherQuestion = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_question_version (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'same session, different question')
                """, otherQuestion, session, UUID.randomUUID());
        assertThatThrownBy(() -> seedGeneration(UUID.randomUUID(), session, otherQuestion, answer,
                UUID.randomUUID(), now))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("qa_generation_answer_fk");
        assertThatThrownBy(() -> seedGeneration(UUID.randomUUID(), session, question, UUID.randomUUID(),
                UUID.randomUUID(), now))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("qa_generation_answer_fk");
        assertThatThrownBy(() -> jdbc.update(INSERT_FEEDBACK_EVIDENCE,
                UUID.randomUUID(), session, otherQuestion, answer, "[]"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("qa_feedback_evidence_answer_fk");
        assertThatThrownBy(() -> jdbc.update(INSERT_FEEDBACK_EVIDENCE,
                UUID.randomUUID(), session, question, answer, "[\"" + UUID.randomUUID() + "\"]"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("bound answer version");
        assertThatThrownBy(() -> jdbc.update(INSERT_QUESTION_ATTACHMENT,
                session, question, UUID.randomUUID(), 0))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("qa_question_attachment_attachment_fk");
        assertThatThrownBy(() -> jdbc.update(INSERT_STREAM_BATCH,
                UUID.randomUUID(), UUID.randomUUID(), 1, 1, Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_generation
                    (id, session_id, question_version_id, answer_version_id, actor_id, access_level,
                     request_id, payload_hash, state, stage, generation_deadline, accepted_at,
                     requested_query_rewrite_enabled, effective_query_rewrite_enabled, effective_thinking_level)
                VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, 'hash', 'QUEUED', 'ACCEPTED', ?, ?, false, false, 'HIGH')
                """, UUID.randomUUID(), session, question, answer, UUID.randomUUID(),
                UUID.randomUUID(), Timestamp.from(now.plusSeconds(60)), Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("options_version");
    }

    @Test
    void sameTransactionMayWriteChildrenBeforeQaParentsAndRetainHistoricalBatches() {
        migrate();
        Instant now = Instant.now();
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        UUID attachment = UUID.randomUUID();
        UUID citation = UUID.randomUUID();
        UUID objectId = UUID.randomUUID();

        TransactionTemplate transaction = new TransactionTemplate(new JdbcTransactionManager(source));
        transaction.executeWithoutResult(status -> {
            jdbc.update(INSERT_STREAM_BATCH, generation, attempt, 1, 1, Timestamp.from(now));
            jdbc.update(INSERT_FEEDBACK_EVIDENCE,
                    UUID.randomUUID(), session, question, answer, "[\"" + citation + "\"]");
            seedGeneration(generation, session, question, answer, attempt, now);
            seedQuestion(session, question);
            jdbc.update(INSERT_QUESTION_ATTACHMENT, session, question, attachment, 0);
            seedAttachment(session, attachment, objectId, now);
            jdbc.update("""
                    INSERT INTO public.qa_citation
                        (citation_id, answer_version_id, material_id, material_version_id,
                         material_file_id, title_snapshot, file_name_snapshot, locator_snapshot, ordinal)
                    VALUES (?, ?, ?, ?, ?, 'material', 'a.pdf', '[]'::jsonb, 4)
                    """, citation, answer, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
            seedAnswer(session, question, answer);
        });
        jdbc.update("UPDATE public.qa_generation SET stream_producer_execution_epoch = 2 WHERE id = ?", generation);
        jdbc.update(INSERT_STREAM_BATCH, generation, attempt, 2, 2, Timestamp.from(now));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_stream_batch", Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> jdbc.update(INSERT_STREAM_BATCH, generation, attempt, 1, 3, Timestamp.from(now)))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("qa_stream_batch_stream_attempt_mismatch");
    }

    @Test
    void independentModuleRowsRemainWritableWithoutFakeCrossDomainParents() {
        migrate();
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO public.student_question_projection
                    (event_id, session_id, question_id, account_id, occurred_at)
                VALUES (?, ?, ?, ?, ?)
                """, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                Timestamp.from(now));

        UUID task = UUID.randomUUID();
        seedTask(task);
        jdbc.update("""
                INSERT INTO public.model_completion_receipt
                    (task_id, generation_id, attempt_id, producer_execution_epoch, final_batch_no)
                VALUES (?, ?, ?, 1, 0)
                """, task, UUID.randomUUID(), UUID.randomUUID());
        UUID call = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, provider, model, operation, purpose, started_at, outcome,
                     answer_version_id, outbound_state, budget_reservation_id)
                VALUES (?, 'fake', 'fake', 'GENERATION', 'QA_GENERATION', ?, 'PREPARED',
                        ?, 'PREPARED', ?)
                """, call, Timestamp.from(now), UUID.randomUUID(), UUID.randomUUID());

        UUID feedbackAnswer = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.feedback
                    (feedback_id, submitter_id, target_type, target_id, target_label, feedback_type,
                     feedback_description, feedback_stage, feedback_revision, evidence_fingerprint,
                     initial_transfer_reason,
                     qa_question_version_id, qa_answer_version_id, qa_citation_ids, qa_material_ids,
                     submitted_at, updated_at)
                VALUES (?, ?, 'ANSWER', ?, '回答', 'ANSWER_ERROR', '答案错误', 'PENDING', 1, ?,
                        'isolation fixture',
                        ?, ?, ARRAY[?]::uuid[], ARRAY[]::uuid[], ?, ?)
                """, UUID.randomUUID(), UUID.randomUUID(), feedbackAnswer, DIGEST,
                UUID.randomUUID(), feedbackAnswer, UUID.randomUUID(), Timestamp.from(now),
                Timestamp.from(now));
    }

    private void seedQuestion(UUID session, UUID question) {
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}'::jsonb)
                """, session, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO public.qa_question_version
                    (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'question')""", question, session, UUID.randomUUID());
    }

    private void seedAnswer(UUID session, UUID question, UUID answer) {
        jdbc.update("""
                INSERT INTO public.qa_answer_version
                    (id, session_id, question_version_id, version_no, state)
                VALUES (?, ?, ?, 1, 'QUEUED')""", answer, session, question);
    }

    private void seedAttachment(UUID session, UUID attachment, UUID objectId, Instant now) {
        jdbc.update("""
                INSERT INTO public.qa_attachment_object
                    (id, immutable_key, media_type, size_bytes, checksum, object_state, created_at)
                VALUES (?, ?, 'text/plain', 4, 'abcd', 'CONFIRMED', ?)
                """, objectId, "qa/attachment/k-isolated-" + objectId, Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_attachment
                    (id, session_id, object_id, filename, media_type, size_bytes, stored_at, expires_at)
                VALUES (?, ?, ?, 'notes.txt', 'text/plain', 4, ?, ?)
                """, attachment, session, objectId, Timestamp.from(now), Timestamp.from(now.plusSeconds(3600)));
    }

    private void seedGeneration(UUID generation, UUID session, UUID question, UUID answer, UUID attempt,
            Instant now) {
        jdbc.update(INSERT_GENERATION, generation, session, question, answer, UUID.randomUUID(),
                UUID.randomUUID(), Timestamp.from(now.plusSeconds(300)), Timestamp.from(now),
                attempt, DEFAULT_OPTIONS_FINGERPRINT);
    }

    @Test
    void quotaCommandDigestsAndResetEventsPreserveConstraints() {
        migrate();
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO public.account_llm_quota_command
                    (actor_id, operation, idempotency_key, request_digest, response_body)
                VALUES (?, 'RESET', 'current-key', ?, '{}')
                """, UUID.randomUUID(), DIGEST);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.account_llm_quota_command
                    (actor_id, operation, idempotency_key, request_digest, response_body)
                VALUES (?, 'RESET', 'bad-digest', 'ABC', '{}')
                """, UUID.randomUUID())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.account_llm_quota_command
                    (actor_id, operation, idempotency_key, request_digest, response_body)
                VALUES (?, 'RESET', 'blank-body', ?, '   ')
                """, UUID.randomUUID(), DIGEST)).isInstanceOf(DataAccessException.class);

        UUID account = UUID.randomUUID();
        UUID batch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, reason, occurred_at, batch_id)
                VALUES (?, 'SELECTED', ?, 4, 4, 2, 3, 'selected', ?, ?)
                """, UUID.randomUUID(), account, Timestamp.from(now), batch);
        jdbc.update("""
                INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, reason, occurred_at, batch_id)
                VALUES (?, 'ALL', NULL, 4, 5, NULL, NULL, 'all', ?, NULL)
                """, UUID.randomUUID(), Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, reason, occurred_at, batch_id)
                VALUES (?, 'POLICY', NULL, 5, 6, NULL, NULL, 'policy', ?, NULL)
                """, UUID.randomUUID(), Timestamp.from(now));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, reason, occurred_at, batch_id)
                VALUES (?, 'SELECTED', NULL, 4, 4, 2, 3, 'bad', ?, ?)
                """, UUID.randomUUID(), Timestamp.from(now), batch)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.account_llm_quota_reset_event
                    (reset_id, reset_scope, account_id, old_global_reset_epoch, new_global_reset_epoch,
                     old_account_reset_epoch, new_account_reset_epoch, reason, occurred_at, batch_id)
                VALUES (?, 'SELECTED', ?, 4, 4, 2, 2, 'bad-step', ?, ?)
                """, UUID.randomUUID(), account, Timestamp.from(now), batch))
                .isInstanceOf(DataAccessException.class);
    }

    private void migrate() {
        Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
    }

    private void seedTask(UUID taskId) {
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO public.model_task
                    (id, caller, request_id, business_ref, operation, stage, provider, model,
                     state, deadline, payload_hash)
                VALUES (?, ?, ?, ?, 'GENERATION', 'GENERATE', 'fake', 'fake', 'QUEUED', ?, 'hash')""",
                taskId, "qa-it-" + taskId, UUID.randomUUID(), taskId.toString(),
                Timestamp.from(now.plusSeconds(300)));
    }

    private void seedAttempt(UUID callId, UUID taskId, UUID itemId, UUID answerVersionId,
            String outboundState, Instant sentAt) {
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, provider, model, operation, purpose, started_at, sent_at, outcome,
                     task_id, item_id, answer_version_id, execution_epoch, outbound_state)
                VALUES (?, 'fake', 'fake', 'GENERATION', 'QA_GENERATION', ?, ?, 'PREPARED',
                        ?, ?, ?, 1, ?)
                """, callId, Timestamp.from(now), sentAt == null ? null : Timestamp.from(sentAt),
                taskId, itemId, answerVersionId, outboundState);
    }

    private Fixture seedParents() {
        UUID sessionId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        UUID generationId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID streamAttemptId = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}'::jsonb)
                """, sessionId, actorId);
        jdbc.update("""
                INSERT INTO public.qa_question_version
                    (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'question')""", questionVersionId, sessionId, questionId);
        jdbc.update("""
                INSERT INTO public.qa_answer_version
                    (id, session_id, question_version_id, version_no, state)
                VALUES (?, ?, ?, 1, 'QUEUED')""", answerVersionId, sessionId, questionVersionId);
        seedGeneration(generationId, sessionId, questionVersionId, answerVersionId, streamAttemptId, now);
        seedTask(taskId);
        jdbc.update("""
                INSERT INTO public.model_task_item (id, task_id, ordinal, input_ref)
                VALUES (?, ?, 0, ?)""", itemId, taskId, answerVersionId.toString());
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, provider, model, operation, purpose, started_at, sent_at, outcome,
                     task_id, item_id, answer_version_id, execution_epoch, outbound_state)
                VALUES (?, 'fake', 'fake', 'GENERATION', 'QA_GENERATION', ?, ?, 'PREPARED',
                        ?, ?, ?, 1, 'SENT')""",
                callId, Timestamp.from(now), Timestamp.from(now), taskId, itemId, answerVersionId);
        assertThat(streamAttemptId).isNotEqualTo(callId);
        return new Fixture(sessionId, questionVersionId, answerVersionId, generationId, taskId,
                itemId, callId, streamAttemptId);
    }

    private record Fixture(UUID sessionId, UUID questionVersionId, UUID answerVersionId,
            UUID generationId, UUID taskId, UUID itemId, UUID callId, UUID streamAttemptId) { }

    private record TraceMessages(UUID system, UUID user, UUID output, UUID plan) { }

    private static final class AdminSettings {
        private final String url;
        private final String username;
        private final String password;

        private AdminSettings(String url, String username, String password) {
            this.url = url;
            this.username = username;
            this.password = password;
        }

        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        private String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        private PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
