package io.github.iy88.project2.qa.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Static Flyway contract checks for the K trace schema, cross-slice constraints and read-only
 * diagnostics. PostgreSQL execution is covered by QaKContractMigrationIT when a disposable
 * database is supplied by the integration runner.
 */
class QaKContractMigrationTest {
    private static final String ACCOUNT = "V2__account_baseline.sql";
    private static final String MATERIAL = "V4__material_baseline.sql";
    private static final String MODEL = "V6__model_baseline.sql";
    private static final String QA = "V10__qa_baseline.sql";
    private static final String PRECHECK = "qa_integrity_inventory.sql";
    private static final String CONSISTENCY = "qa_read_only_consistency.sql";

    @Test
    void consolidatedBaselinesUseDomainScopedNumbers() throws IOException {
        Set<String> migrations = migrationFiles();
        assertThat(migrations).contains(ACCOUNT, MATERIAL, MODEL, QA,
                "V11__semantic_projections.sql", "V12__maintenance_redrive.sql", "V13__recovery_ledger.sql",
                "V14__qa_course_evidence.sql", "V15__course_practice.sql", "V16__mistake_notebook.sql");
        List<String> versions = migrations.stream().map(this::version)
                .sorted(Comparator.comparingInt(Integer::parseInt)).toList();
        assertThat(versions).doesNotHaveDuplicates();
        assertThat(versions).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16");
        assertThat(versions).doesNotContain("90", "91", "92", "93", "100", "101");
        assertThat(version(QA)).isEqualTo("10");

        String account = stripComments(sql("db/migration/" + ACCOUNT));
        assertThat(account)
                .contains("CREATE TABLE public.account_llm_quota_command")
                .contains("batch_id uuid")
                .contains("progress_seq")
                .contains("CREATE VIEW public.account_llm_quota_consumption")
                .contains("CREATE EXTENSION IF NOT EXISTS pg_trgm");
        assertThat(account).doesNotContain("ALTER TABLE").doesNotContain("NOT VALID");

        String qa = stripComments(sql("db/migration/" + QA));
        assertThat(qa)
                .doesNotContain("qa_answer_part")
                .doesNotContain("qa_part_citation")
                .doesNotContain("qa_part_citation_same_answer")
                .doesNotContain("markdownAppend");
    }

    @Test
    void pendingRouteIndexBelongsToSharedBaseline() throws IOException {
        assertThat(stripComments(sql("db/migration/V1__shared_baseline.sql")))
                .contains("CREATE INDEX async_outbox_route_due",
                        "(recovery_epoch, destination, routing_key, next_publish_at, message_id)")
                .doesNotContain("CREATE INDEX async_outbox_due");
    }

    @Test
    void titleAndLifecycleBelongToExistingBaselines() throws IOException {
        assertThat(stripComments(sql("db/migration/" + MODEL)))
                .contains("'QA_TITLE'", "reasoning_tokens bigint", "model_attempt_reasoning_tokens_check");
        assertThat(stripComments(sql("db/migration/" + QA)))
                .contains("CREATE TABLE public.qa_title_task", "qa_title_task_due")
                .contains("generated_title varchar(32)", "qa_session_title_question_fk", "'TITLE_OUTPUT'")
                .containsIgnoringCase("expires_at timestamptz,")
                .contains("revoked boolean NOT NULL DEFAULT false");
    }

    @Test
    void leaseFieldsBelongToTheirDomainBaselines() throws IOException {
        assertThat(stripComments(sql("db/migration/" + ACCOUNT))).contains("delivery_outcome text");
        assertThat(stripComments(sql("db/migration/" + MATERIAL))).contains("lease_heartbeat_at timestamptz");
        assertThat(stripComments(sql("db/migration/" + MODEL))).contains("lease_expires_at timestamptz");
        assertThat(stripComments(sql("db/migration/" + QA)))
                .containsIgnoringCase("lease_heartbeat_at timestamptz")
                .contains("intake_deadline timestamptz", "CREATE INDEX ix_qa_attachment_live_epoch");
    }

    @Test
    void messageAndCallTablesFreezeTwoChannelContractAndTraceStates() throws IOException {
        String sql = stripComments(sql("db/migration/" + QA));
        assertThat(sql)
                .contains("CREATE TABLE public.qa_llm_message")
                .contains("message_id uuid PRIMARY KEY")
                .contains("role text NOT NULL CHECK (role IN ('SYSTEM', 'USER', 'ASSISTANT'))")
                .contains("message_status text NOT NULL CHECK")
                .contains("content text NOT NULL DEFAULT ''")
                .contains("thinking text,")
                .contains("source text NOT NULL CHECK (source IN (")
                .contains("'SYSTEM_TEMPLATE'")
                .contains("'APPLICATION_CONTEXT'")
                .contains("'QUESTION_VERSION'")
                .contains("'ANSWER_VERSION'")
                .contains("'PLAN_OUTPUT'")
                .contains("'ASSISTANT_OUTPUT'")
                .contains("'EFFECTIVE_INPUT'")
                .contains("source_version_id uuid")
                .contains("answer_version_id uuid REFERENCES public.qa_answer_version (id)")
                .contains("sealed_at timestamptz")
                .contains("qa_llm_message_answer_assistant")
                .contains("qa_llm_message_output_source_pair")
                .contains("qa_llm_message_sealed_status_pair")
                .contains("qa_llm_message_completed_has_text")
                .contains("public.qa_llm_text_is_trace_safe(content)")
                .contains("public.qa_llm_text_is_trace_safe(thinking)")
                .contains("CREATE TRIGGER qa_llm_message_guard")
                .contains("sealed QA message is immutable")
                .contains("QA message content is append-only")
                .contains("QA message thinking is append-only and cannot be cleared")
                .contains("CREATE TABLE public.qa_llm_call")
                .contains("call_id uuid PRIMARY KEY")
                .contains("call_status text NOT NULL DEFAULT 'PREPARED' CHECK")
                .contains("'OUTBOUND_AUTHORIZED'")
                .contains("'SENT'", "'SUCCEEDED'", "'FAILED'", "'UNKNOWN'")
                .contains("output_status text NOT NULL DEFAULT 'NONE' CHECK")
                .contains("'NONE'", "'PARTIAL'", "'COMPLETE'")
                .contains("output_bound_at timestamptz")
                .contains("qa_llm_call_actual_attempt_fk")
                .contains("REFERENCES public.model_attempt (call_id)")
                .contains("qa_llm_call_output_message_fk")
                .contains("qa_llm_call_output_status_pair")
                .contains("qa_llm_call_unsent_no_output")
                .contains("qa_llm_call_output_binding_guard")
                .contains("unsent QA call cannot bind an output message")
                .contains("qa_llm_call_guard")
                .contains("QA call status transition is invalid")
                .contains("CONSTRAINT qa_llm_call_output_message_key UNIQUE (output_message_id)")
                .contains("stage text NOT NULL CHECK (stage IN ('PLAN', 'QUERY_EMBEDDING', 'RERANK', 'GENERATE', 'TITLE'))")
                .contains("CREATE VIEW public.qa_llm_call_trace")
                .contains("a.provider")
                .contains("a.model")
                .contains("a.purpose")
                .contains("a.sent_at")
                .contains("a.error_code AS failure_code")
                .contains("CREATE TABLE public.qa_llm_call_input")
                .contains("PRIMARY KEY (call_id, ordinal)")
                .contains("CONSTRAINT qa_llm_call_input_message_key UNIQUE (call_id, message_id)")
                .contains("CONSTRAINT qa_llm_call_input_identity_key UNIQUE (call_id, ordinal, message_id)")
                .contains("ordinal integer NOT NULL CHECK (ordinal >= 0)");
        assertThat(sql).doesNotContain("source_refs");
        assertThat(sql.toLowerCase()).doesNotContain("bytea").doesNotContain("blob");
    }

    @Test
    void traceObjectReferencesStayMetadataOnlyWithoutSurvivalForeignKeys() throws IOException {
        String traceSql = stripComments(sql("db/migration/" + QA));
        String sql = traceSql.substring(
                traceSql.indexOf("CREATE TABLE public.qa_llm_call_input_object"),
                traceSql.indexOf("CREATE FUNCTION public.qa_stream_batch_stream_guard"));
        assertThat(traceSql).contains("qa_llm_text_is_trace_safe");
        assertThat(sql)
                .contains("CREATE TABLE public.qa_llm_call_input_object")
                .contains("PRIMARY KEY (call_id, input_ordinal, object_ordinal)")
                .contains("qa_llm_call_input_object_input_fk")
                .contains("FOREIGN KEY (call_id, input_ordinal, message_id)")
                .contains("REFERENCES public.qa_llm_call_input (call_id, ordinal, message_id)")
                .contains("object_domain text NOT NULL CHECK (object_domain IN (")
                .contains("'QA_ATTACHMENT_ORIGINAL'")
                .contains("'QA_ATTACHMENT_IMAGE'")
                .contains("'MATERIAL_FILE'")
                .contains("'MATERIAL_IMAGE'")
                .contains("material_id uuid")
                .contains("channel text NOT NULL DEFAULT 'CONTENT'")
                .contains("channel IN ('CONTENT', 'THINKING')")
                .contains("object_id uuid NOT NULL")
                .contains("content_offset integer NOT NULL CHECK (content_offset >= 0)")
                .contains("qa_llm_call_input_object_domain_pair")
                .contains("qa_llm_call_input_object_guard");
        assertThat(sql)
                .doesNotContain("REFERENCES public.qa_attachment_object (id)")
                .doesNotContain("REFERENCES public.qa_attachment (id)")
                .doesNotContain("REFERENCES public.material_object (id)")
                .doesNotContain("REFERENCES public.material_version (id)")
                .doesNotContain("REFERENCES public.material_file (id)")
                .doesNotContain("REFERENCES public.qa_attachment_image")
                .doesNotContain("REFERENCES public.qa_attachment_extraction")
                .doesNotContain("REFERENCES public.material_extraction_image")
                .doesNotContain("immutable_key")
                .doesNotContain("object_key");
    }

    @Test
    void crossSliceConstraintsPreserveMetadataAndLogicalStreamLinks() throws IOException {
        String sql = allMigrationSql();
        assertThat(sql)
                .contains("qa_question_parent_answer_fk")
                .contains("qa_attachment_upload_confirmed_fk")
                .contains("qa_generation_context_question_fk")
                .contains("qa_generation_context_answer_fk")
                .contains("qa_citation_answer_ordinal_unique")
                .contains("qa_stream_event_delta_contract")
                .contains("qa_stream_batch_stream_guard")
                .contains("qa_stream_batch_stream_attempt_mismatch")
                .contains("model_completion_receipt_task_fk")
                .contains("model_completion_receipt_stream_guard")
                .contains("model_completion_receipt_stream_attempt_mismatch")
                .contains("model_attempt_task_fk")
                .contains("model_attempt_task_item_fk")
                .contains("model_attempt_retry_fk")
                .contains("model_attempt_task_item_pair")
                .contains("qa_feedback_evidence_citation_ids_array")
                .contains("qa_feedback_evidence_citations_guard")
                .contains("feedback_qa_scope_guard")
                .contains("student_question_projection_activity_guard")
                .contains("stream_attempt_id")
                .contains("'answerVersionId'")
                .contains("'channel'")
                .contains("'CONTENT'")
                .contains("'THINKING'")
                .contains("'textAppend'");
        assertThat(sql).doesNotContain("NOT VALID");
        assertThat(Pattern.compile(
                "FOREIGN KEY\\s*\\(attempt_id\\)\\s*REFERENCES public\\.model_attempt",
                Pattern.CASE_INSENSITIVE).matcher(sql).find())
                .as("stream/receipt attempt_id is a logical stream attempt, not model_attempt.call_id")
                .isFalse();
        assertThat(sql)
                .doesNotContain("qa_stream_batch_attempt_fk")
                .doesNotContain("model_completion_receipt_attempt_fk")
                .doesNotContain("model_completion_receipt_generation_fk")
                .doesNotContain("student_question_projection_event_fk")
                .doesNotContain("student_question_projection_activity_fk")
                .doesNotContain("feedback_qa_question_fk")
                .doesNotContain("feedback_qa_answer_fk")
                .doesNotContain("feedback_related_material_version_fk")
                .doesNotContain("qa_feedback_evidence_feedback_fk")
                .doesNotContain("model_attempt_answer_fk")
                .doesNotContain("model_attempt_reservation_fk")
                .doesNotContain("account_llm_budget_reservation_attempt_fk")
                .doesNotContain("qa_citation_material_fk")
                .doesNotContain("qa_citation_material_file_fk")
                .doesNotContain("qa_answer_basis_material_fk")
                .doesNotContain("qa_answer_part")
                .doesNotContain("qa_part_citation")
                .doesNotContain("qa_part_citation_same_answer")
                .doesNotContain("qa_llm_call_input_object_material_file_fk")
                .doesNotContain("material_file_version_id_key");
        assertThat(sql)
                .doesNotContain("DELETE FROM")
                .doesNotContain("TRUNCATE")
                .doesNotContain("DROP TABLE")
                .doesNotContain("UPDATE public.qa_stream_event");
    }

    @Test
    void d7SelectionConstraintsPreservePolicyAndAllSemantics() throws IOException {
        String sql = stripComments(sql("db/migration/" + ACCOUNT));
        assertThat(sql)
                .contains("account_llm_quota_command_digest_check")
                .contains("account_llm_quota_command_response_check")
                .contains("account_llm_quota_reset_event_scope_pair")
                .contains("account_llm_quota_reset_event_epoch_step")
                .contains("account_llm_quota_reset_event_positive_epoch")
                .contains("request_digest ~ '^[a-f0-9]{64}$'")
                .contains("btrim(response_body) <> ''")
                .contains("(reset_scope = 'SELECTED') = (account_id IS NOT NULL)")
                .contains("(reset_scope = 'SELECTED') = (old_account_reset_epoch IS NOT NULL)")
                .contains("(reset_scope = 'SELECTED') = (new_account_reset_epoch IS NOT NULL)")
                .contains("(reset_scope = 'SELECTED') = (batch_id IS NOT NULL)")
                .contains("new_global_reset_epoch = old_global_reset_epoch")
                .contains("new_account_reset_epoch = old_account_reset_epoch + 1")
                .contains("reset_scope IN ('ALL', 'POLICY')")
                .contains("new_global_reset_epoch = old_global_reset_epoch + 1")
                .doesNotContain("NOT VALID");
    }

    @Test
    void diagnosticSqlIsReadOnlyAndCoversCurrentMessageCitationAndConsistency() throws IOException {
        for (String name : List.of(PRECHECK, CONSISTENCY)) {
            String raw = sql("db/diagnostics/" + name);
            String body = stripComments(raw).trim();
            assertThat(body).as(name).isNotBlank();
            assertThat(body).as(name).containsIgnoringCase("SELECT");
            String withoutLiterals = body.replaceAll("'(?:''|[^'])*'", "''");
            assertThat(Pattern.compile(
                    "\\b(INSERT|UPDATE|DELETE|MERGE|ALTER|DROP|CREATE|TRUNCATE|GRANT|REVOKE|"
                            + "COPY|CALL|DO|VACUUM|ANALYZE|LOCK|SET)\\b",
                    Pattern.CASE_INSENSITIVE).matcher(withoutLiterals).find())
                    .as(name + " must be read-only")
                    .isFalse();
            assertThat(body.substring(0, Math.min(body.length(), 16)).toUpperCase())
                    .as(name + " starts with SELECT")
                    .contains("SELECT");
        }
        String precheck = stripComments(sql("db/diagnostics/" + PRECHECK));
        assertThat(precheck)
                .contains("qa_stream_event")
                .contains("qa_stream_event_delta_contract_violation")
                .contains("qa_llm_message")
                .contains("qa_answer_basis")
                .contains("qa_citation")
                .contains("qa_generation")
                .contains("model_completion_receipt_stream_attempt_mismatch")
                .contains("qa_stream_batch_generation_missing")
                .contains("qa_stream_batch_historical_producer")
                .contains("qa_feedback_evidence")
                .contains("feedback_qa_scope_mismatch")
                .doesNotContain("qa_answer_part")
                .doesNotContain("qa_part_citation")
                .doesNotContain("markdownAppend");
        String consistency = stripComments(sql("db/diagnostics/" + CONSISTENCY));
        assertThat(consistency)
                .contains("qa_llm_message")
                .contains("qa_llm_call")
                .contains("qa_llm_call_trace")
                .contains("qa_llm_call_input")
                .contains("qa_llm_call_input_object")
                .contains("convalidated")
                .contains("thinking")
                .contains("qa_stream_event")
                .contains("qa_stream_event_delta_contract_violation")
                .contains("qa_llm_text_is_trace_safe")
                .contains("qa_llm_call_unsent_output_binding")
                .contains("qa_llm_call_output_status_mismatch")
                .contains("qa_citation_answer_missing")
                .contains("qa_answer_basis_material_mismatch")
                .contains("qa_feedback_evidence_citation_shape_or_owner")
                .contains("feedback_qa_scope_mismatch")
                .doesNotContain("qa_answer_part")
                .doesNotContain("qa_part_citation")
                .doesNotContain("markdownAppend");
    }

    private String version(String migration) {
        return migration.substring(1, migration.indexOf("__"));
    }

    private String allMigrationSql() throws IOException {
        StringBuilder all = new StringBuilder();
        for (String migration : migrationFiles()) {
            all.append(stripComments(sql("db/migration/" + migration))).append('\n');
        }
        return all.toString();
    }

    private Set<String> migrationFiles() throws IOException {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        Enumeration<URL> resources = loader.getResources("db/migration");
        Set<String> names = new TreeSet<>();
        while (resources.hasMoreElements()) {
            URL url = resources.nextElement();
            if ("file".equals(url.getProtocol())) {
                Path directory = Path.of(url.getPath());
                if (Files.isDirectory(directory)) {
                    try (Stream<Path> files = Files.list(directory)) {
                        files.filter(path -> path.toString().endsWith(".sql"))
                                .forEach(path -> names.add(path.getFileName().toString()));
                    }
                }
            } else if ("jar".equals(url.getProtocol())) {
                JarURLConnection connection = (JarURLConnection) url.openConnection();
                try (JarFile jar = connection.getJarFile()) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        String name = entries.nextElement().getName();
                        if (name.startsWith("db/migration/V") && name.endsWith(".sql")) {
                            names.add(name.substring(name.lastIndexOf('/') + 1));
                        }
                    }
                }
            }
        }
        return names;
    }

    private String sql(String path) throws IOException {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        try (InputStream input = loader.getResourceAsStream(path)) {
            assertThat(input).as("classpath resource %s", path).isNotNull();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private String stripComments(String sql) {
        return sql.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)--.*$", " ");
    }
}
