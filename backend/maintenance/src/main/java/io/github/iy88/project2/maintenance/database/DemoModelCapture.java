package io.github.iy88.project2.maintenance.database;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Replays a closed, sanitized set of completed calls. No model client or queue is needed. */
record DemoModelCapture(String records, String vectors) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern TIME = Pattern.compile("@time\\.(-?[0-9]+)@");
    // Only these tables, in FK order, can be populated by the bundled resource.
    private static final List<String> TABLES = List.of(
            "qa_question_attachment",
            "qa_question_activity", "student_question_projection", "qa_generation", "qa_generation_context",
            "qa_citation", "qa_answer_basis", "qa_generation_model_stage", "qa_title_task",
            "model_task", "model_task_item", "model_attempt", "model_completion_receipt",
            "qa_llm_message", "qa_llm_call", "qa_llm_call_input", "qa_llm_call_input_object",
            "qa_stream_batch", "qa_stream_event", "account_llm_quota_window", "account_llm_quota_state",
            "account_llm_budget_reservation", "account_llm_quota_usage");

    static DemoModelCapture load() throws IOException {
        try (var gzip = new GZIPInputStream(new ByteArrayInputStream(DemoQaAssets.readAsset("vectors.json.gz")))) {
            return new DemoModelCapture(new String(DemoQaAssets.readAsset("capture.json"), StandardCharsets.UTF_8),
                    new String(gzip.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static String rebase(String source, Instant anchor) {
        return TIME.matcher(source).replaceAll(match ->
                anchor.plus(Long.parseLong(match.group(1)), ChronoUnit.MICROS).toString());
    }

    void restore(DemoContext ctx) {
        Instant anchor = ctx.next();
        String bound = bindPublications(ctx, rebase(records, anchor));
        for (String owner : List.of("student", "field0", "field5")) {
            bound = bound.replace("@account." + owner + "@", ctx.account(owner).id().toString());
        }
        JsonNode data = JSON.readTree(bound);
        DemoCaptureChecks.validate(data);
        restoreHistory(ctx, data);
        for (String table : TABLES) {
            JsonNode rows = data.required(table);
            if (!rows.isArray() || rows.isEmpty()) {
                throw new IllegalStateException("Incomplete demo capture: " + table);
            }
            String sql = "INSERT INTO public." + table
                    + " SELECT * FROM jsonb_populate_recordset(NULL::public." + table + ", ?::jsonb)";
            if (ctx.insert(sql, JSON.writeValueAsString(rows)) != rows.size()) {
                throw new IllegalStateException("Incomplete demo replay: " + table);
            }
        }
        DemoQuotaSeed.bindPolicy(ctx);
        restoreVectors(ctx, anchor, DemoCaptureChecks.vectorCount(data));
        verify(ctx, data);
    }

    // Course IDs and section IDs are stable, but each approved content and paper has a new ID.
    // Bind all nested evidence, snapshots and log records before decoding the captured JSON.
    private static String bindPublications(DemoContext ctx, String records) {
        for (String key : DemoCourseCatalog.KEYS) {
            var content = ctx.courses.get(key).contentIds().get("c0");
            records = records.replace("@content." + key + "@", content.toString());
            String prefix = "@paper." + key + ".";
            if (!records.contains(prefix)) {
                continue;
            }
            var papers = ctx.jdbc.queryForList("""
                    SELECT id::text, coalesce(section_id::text, 'course') AS scope
                    FROM public.course_practice WHERE content_id = ?
                    """, content);
            for (var paper : papers) {
                records = records.replace(prefix + paper.get("scope") + "@", paper.get("id").toString());
            }
        }
        if (records.contains("@content.") || records.contains("@paper.")) {
            throw new IllegalStateException("Unbound demo publication");
        }
        return records;
    }

    private static void restoreHistory(DemoContext ctx, JsonNode data) {
        ctx.insert("""
                INSERT INTO public.qa_session
                SELECT * FROM jsonb_populate_recordset(NULL::public.qa_session, ?::jsonb)
                """, JSON.writeValueAsString(data.required("qa_session")));
        // Parent answer and question FKs are immediate. Replay each question before its children.
        String answers = JSON.writeValueAsString(data.required("qa_answer_version"));
        for (var question : data.required("qa_question_version")) {
            ctx.insert("""
                    INSERT INTO public.qa_question_version
                    SELECT * FROM jsonb_populate_record(NULL::public.qa_question_version, ?::jsonb)
                    """, JSON.writeValueAsString(question));
            ctx.insert("""
                    INSERT INTO public.qa_answer_version
                    SELECT * FROM jsonb_populate_recordset(NULL::public.qa_answer_version, ?::jsonb)
                    WHERE question_version_id = ?::uuid
                    """, answers, question.required("id").asString());
        }
    }

    private void restoreVectors(DemoContext ctx, Instant anchor, int expected) {
        // Submitted course content receives a new UUID and freeze digest on every installation.
        // SnapshotStore also compares every chunk key and exact embedding text before use.
        int restored = ctx.insert("""
                INSERT INTO public.search_vector_snapshot
                SELECT s.kind, s.subject_id, a.candidate_id, a.publication_epoch, s.model_generation,
                       s.chunk_key, a.input_digest, s.model_id, s.vector_dimensions, s.embedding,
                       s.title, s.text_content, s.locator,
                       CASE WHEN s.kind = 'COURSE' THEN
                           jsonb_set(s.projection_document, '{contentId}', to_jsonb(a.candidate_id))
                       ELSE s.projection_document END, s.created_at
                FROM jsonb_populate_recordset(NULL::public.search_vector_snapshot, ?::jsonb) s
                JOIN (
                    SELECT 'COURSE' AS kind, course_id AS subject_id, content_id AS candidate_id,
                           publication_epoch, input_digest
                    FROM public.course_publication WHERE status = 'PENDING'
                    UNION ALL
                    SELECT 'MATERIAL', v.material_id, v.id, m.source_revision + 1, v.index_input_digest
                    FROM public.material_version v JOIN public.material m ON m.id = v.material_id
                    WHERE v.version_status = 'APPROVED_PENDING_PUBLICATION'
                ) a ON a.kind = s.kind AND a.subject_id = s.subject_id
                   AND (s.kind = 'COURSE' OR a.candidate_id = s.candidate_id)
                WHERE s.model_id = ? AND s.vector_dimensions = ?
                """, rebase(vectors, anchor),
                ctx.external.values().getProperty("DASHSCOPE_EMBEDDING_MODEL", "qwen3.7-text-embedding-flash"),
                Integer.parseInt(ctx.external.values().getProperty("EMBEDDING_DIMENSIONS", "1024")));
        if (restored != expected || restored != JSON.readTree(vectors).size()) {
            throw new IllegalStateException("Demo vectors do not match the catalog or embedding model: " + restored);
        }
    }

    private static void verify(DemoContext ctx, JsonNode data) {
        String attempts = JSON.writeValueAsString(data.required("model_attempt"));
        Integer recorded = ctx.jdbc.queryForObject("""
                SELECT count(DISTINCT a.call_id)
                FROM jsonb_to_recordset(?::jsonb) AS captured(call_id uuid)
                JOIN public.model_attempt a USING (call_id)
                JOIN public.account_llm_budget_reservation b ON b.attempt_id = a.call_id
                    AND b.reservation_id = a.budget_reservation_id AND b.account_id = a.account_id
                    AND b.reservation_status = 'SETTLED' AND b.usage_state = 'ACTUAL'
                    AND b.provider_request_id = a.provider_request_id
                    AND b.settled_cost = a.actual_cost AND b.settled_at IS NOT NULL
                JOIN public.qa_generation g ON g.answer_version_id = a.answer_version_id
                LEFT JOIN public.model_task t ON t.id = a.task_id AND t.state = 'SUCCEEDED'
                    AND t.result_ref = a.call_id::text
                LEFT JOIN public.model_task_item i ON i.id = a.item_id AND i.task_id = t.id
                    AND i.state = 'SUCCEEDED' AND i.result_ref = a.call_id::text
                LEFT JOIN public.qa_llm_call c ON c.call_id = a.call_id AND c.generation_id = g.id
                    AND c.call_status = 'SUCCEEDED'
                LEFT JOIN public.qa_llm_message m ON m.message_id = c.output_message_id
                    AND m.message_status = 'COMPLETED' AND m.sealed_at IS NOT NULL
                    AND m.content ~ '[^[:space:]]' AND c.output_status = 'COMPLETE'
                LEFT JOIN public.qa_title_task title ON title.call_id = a.call_id
                    AND title.generation_id = g.id AND title.task_state = 'SUCCEEDED'
                WHERE a.purpose = 'QA_QUERY' OR (i.id IS NOT NULL AND (
                    (a.purpose = 'QA_RERANK' AND c.stage = 'RERANK')
                    OR (EXISTS (SELECT 1 FROM public.qa_llm_call_input x WHERE x.call_id = c.call_id)
                        AND ((a.purpose = 'QA_TITLE' AND c.stage = 'TITLE'
                              AND title.id IS NOT NULL AND m.source = 'TITLE_OUTPUT')
                          OR (a.purpose = 'QA_PLAN' AND c.stage = 'PLAN' AND m.source = 'PLAN_OUTPUT')
                          OR (a.purpose = 'QA_GENERATION' AND c.stage = 'GENERATE'
                              AND m.source = 'ASSISTANT_OUTPUT' AND m.answer_version_id = g.answer_version_id)))))
                """, Integer.class, attempts);
        Integer complete = ctx.jdbc.queryForObject("""
                SELECT count(DISTINCT g.answer_version_id)
                FROM jsonb_to_recordset(?::jsonb) AS captured(call_id uuid)
                JOIN public.model_attempt a USING (call_id)
                JOIN public.model_completion_receipt r ON r.task_id = a.task_id
                JOIN public.qa_generation g ON r.generation_id = g.id AND r.attempt_id = g.stream_attempt_id
                    AND g.answer_version_id = a.answer_version_id AND g.state = 'COMPLETED'
                    AND r.producer_execution_epoch = g.stream_producer_execution_epoch
                    AND r.final_batch_no = g.committed_batch_no
                JOIN public.qa_stream_event e ON e.answer_version_id = g.answer_version_id
                    AND e.event_type = 'completed'
                WHERE a.purpose = 'QA_GENERATION'
                    AND e.payload->'contextUsage'->>'countKind' = 'EXACT'
                    AND (e.payload->'contextUsage'->>'usedInputTokens')::bigint =
                        CASE WHEN g.effective_thinking_level = 'OFF' THEN a.total_tokens
                             ELSE a.total_tokens - a.reasoning_tokens END
                """, Integer.class, attempts);
        if (data.required("account_llm_budget_reservation").size() != recorded
                || data.required("qa_generation").size() != complete) {
            throw new IllegalStateException("Incomplete demo model records: " + recorded + "/" + complete);
        }
    }
}
