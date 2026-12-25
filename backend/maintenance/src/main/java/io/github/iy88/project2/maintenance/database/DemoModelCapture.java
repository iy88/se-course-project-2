package io.github.iy88.project2.maintenance.database;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
        String bound = rebase(records, anchor);
        for (String owner : List.of("student", "field0", "field5")) {
            bound = bound.replace("@account." + owner + "@", ctx.account(owner).id().toString());
        }
        JsonNode data = JSON.readTree(bound);
        validate(data);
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
        restoreVectors(ctx, anchor);
        verify(ctx, data);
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

    private void restoreVectors(DemoContext ctx, Instant anchor) {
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
        if (restored != 239) {
            throw new IllegalStateException("Demo vectors do not match the catalog or embedding model: " + restored);
        }
    }

    static void validate(JsonNode data) {
        Map<String, Integer> expected = Map.of("COURSE_INDEX", 43, "MATERIAL_INDEX", 11,
                "QA_QUERY", 13, "QA_RERANK", 8, "QA_GENERATION", 8, "QA_TITLE", 5, "QA_PLAN", 2);
        Map<String, Integer> counts = new HashMap<>();
        Map<JsonNode, String> levels = new HashMap<>();
        for (var task : data.required("qa_generation")) {
            levels.put(task.required("answer_version_id"), task.required("effective_thinking_level").asString());
        }
        for (JsonNode attempt : data.required("model_attempt")) {
            String purpose = attempt.required("purpose").asString();
            counts.merge(purpose, 1, Integer::sum);
            validateUsage(attempt, purpose, levels);
        }
        if (!counts.equals(expected)) {
            throw new IllegalStateException("Incomplete demo calls");
        }
        Map.of("qa_llm_call", 23, "qa_llm_call_input", 54, "qa_llm_call_input_object", 2,
                "qa_title_task", 5, "model_completion_receipt", 8, "account_llm_budget_reservation", 36,
                "account_llm_quota_usage", 26, "qa_generation_model_stage", 26, "qa_stream_batch", 248,
                "qa_stream_event", 264).forEach((table, size) -> {
                    if (data.required(table).size() != size) {
                        throw new IllegalStateException("Incomplete demo capture: " + table);
                    }
                });
        validateContinuation(data);
    }

    private static void validateUsage(JsonNode attempt, String purpose, Map<JsonNode, String> levels) {
        boolean generation = List.of("QA_GENERATION", "QA_TITLE", "QA_PLAN").contains(purpose);
        long input = tokens(attempt, "tokens_in");
        long output = generation ? tokens(attempt, "tokens_out") : 0;
        boolean thinking = "QA_GENERATION".equals(purpose)
                && thinkingEnabled(levels.get(attempt.required("answer_version_id")));
        if ((thinking || !attempt.required("reasoning_tokens").isNull())
                && (!generation || tokens(attempt, "reasoning_tokens") > output)) {
            throw new IllegalStateException("Invalid demo reasoning_tokens");
        }
        if (!"SUCCEEDED".equals(attempt.required("outcome").asString())
                || attempt.required("sent_at").isNull() || attempt.required("ended_at").isNull()
                || !attempt.required("actual_cost").isNumber()
                || generation != "GENERATION".equals(attempt.required("operation").asString())
                || generation && tokens(attempt, "cache_hit_input_tokens") > input
                || tokens(attempt, "total_tokens") != Math.addExact(input, output)) {
            throw new IllegalStateException("Invalid demo usage: " + purpose);
        }
    }

    private static boolean thinkingEnabled(String level) {
        return switch (level) {
            case "OFF" -> false;
            case "LOW", "MEDIUM", "HIGH" -> true;
            case null, default -> throw new IllegalStateException("Missing or invalid demo thinking level");
        };
    }

    private static void validateContinuation(JsonNode data) {
        var calls = new HashMap<JsonNode, JsonNode>();
        for (var call : data.required("qa_llm_call")) {
            if ("GENERATE".equals(call.required("stage").asString())) {
                calls.put(call.required("output_message_id"), call.required("call_id"));
            }
        }
        var inputs = new HashMap<JsonNode, java.util.SortedMap<Integer, JsonNode>>();
        for (var row : data.required("qa_llm_call_input")) {
            inputs.computeIfAbsent(row.required("call_id"), key -> new java.util.TreeMap<>())
                    .put(row.required("ordinal").asInt(), row.required("message_id"));
        }
        var question = data.required("qa_question_version").valueStream()
                .filter(row -> !row.required("parent_answer_id").isNull()).findFirst().orElseThrow();
        var parent = question.required("parent_answer_id");
        var child = data.required("qa_answer_version").valueStream()
                .filter(row -> question.required("id").equals(row.required("question_version_id")))
                .findFirst().orElseThrow().required("id");
        var before = inputs.get(calls.get(parent));
        var after = inputs.get(calls.get(child));
        if (before == null || after == null || !before.equals(after.headMap(before.size()))
                || !parent.equals(after.get(before.size()))) {
            throw new IllegalStateException("Incomplete demo generation prefix");
        }
        var previous = data.required("qa_llm_call_input_object").valueStream()
                .filter(row -> calls.get(parent).equals(row.required("call_id"))).toList();
        if (previous.isEmpty() || previous.stream().anyMatch(row -> {
            var copy = (tools.jackson.databind.node.ObjectNode) row.deepCopy();
            copy.set("call_id", calls.get(child));
            return data.required("qa_llm_call_input_object").valueStream().noneMatch(copy::equals);
        })) {
            throw new IllegalStateException("Incomplete demo media prefix");
        }
    }

    private static long tokens(JsonNode attempt, String field) {
        JsonNode value = attempt.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalStateException("Missing or invalid demo usage: " + field);
        }
        return value.asLong();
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
        if (!Integer.valueOf(36).equals(recorded) || !Integer.valueOf(8).equals(complete)) {
            throw new IllegalStateException("Incomplete demo model records: " + recorded + "/" + complete);
        }
    }
}
