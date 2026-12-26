package io.github.iy88.project2.maintenance.database;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** Validate receipts and the provider message prefix before replaying any row. */
final class DemoCaptureChecks {
    private DemoCaptureChecks() { }

    static void validate(JsonNode data) {
        var requestIds = new HashSet<String>();
        var levels = new HashMap<JsonNode, String>();
        var inputs = new HashMap<JsonNode, Integer>();
        var calls = new HashSet<JsonNode>();
        int reservations = 0;
        int generations = 0;
        int titles = 0;
        for (var task : data.required("qa_generation")) {
            levels.put(task.required("answer_version_id"), task.required("effective_thinking_level").asString());
        }
        for (JsonNode attempt : data.required("model_attempt")) {
            String purpose = attempt.required("purpose").asString();
            JsonNode request = attempt.path("provider_request_id");
            if (!request.isString() || request.asString().isBlank() || !requestIds.add(request.asString())) {
                throw new IllegalStateException("Missing or duplicate provider request ID");
            }
            validateUsage(attempt, purpose, levels);
            if (purpose.startsWith("QA_")) {
                reservations++;
                if (!"QA_QUERY".equals(purpose)) {
                    calls.add(attempt.required("call_id"));
                }
            }
            if ("GENERATION".equals(attempt.required("operation").asString())) {
                inputs.put(attempt.required("call_id"), attempt.required("input_count").asInt());
            }
            if ("QA_GENERATION".equals(purpose)) {
                generations++;
            } else if ("QA_TITLE".equals(purpose)) {
                titles++;
            }
        }
        expect(data, "account_llm_budget_reservation", reservations);
        expect(data, "qa_generation", generations);
        expect(data, "model_completion_receipt", generations);
        expect(data, "qa_title_task", titles);
        expect(data, "qa_llm_call", calls.size());
        expect(data, "qa_stream_batch", sum(data, "qa_generation", "committed_batch_no"));
        expect(data, "qa_stream_event", sum(data, "qa_session", "stream_seq"));
        validateContinuation(data, inputs);
    }

    static int vectorCount(JsonNode data) {
        return data.required("model_attempt").valueStream()
                .filter(row -> List.of("COURSE_INDEX", "MATERIAL_INDEX").contains(row.required("purpose").asString()))
                .mapToInt(row -> row.required("input_count").asInt()).sum();
    }

    private static int sum(JsonNode data, String table, String field) {
        return data.required(table).valueStream().mapToInt(row -> row.required(field).asInt()).sum();
    }

    private static void expect(JsonNode data, String table, int expected) {
        if (expected <= 0 || data.required(table).size() != expected) {
            throw new IllegalStateException("Incomplete demo capture: " + table);
        }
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

    private static void validateContinuation(JsonNode data, Map<JsonNode, Integer> expected) {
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
        expected.forEach((call, count) -> {
            var ordered = inputs.get(call);
            if (ordered == null || ordered.size() != count || ordered.firstKey() != 0
                    || ordered.lastKey() != count - 1) {
                throw new IllegalStateException("Incomplete demo generation prefix");
            }
        });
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
}
