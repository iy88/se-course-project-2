package io.github.iy88.project2.qa.rag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** Strict parser and normalizer for structured PLAN model output with bounded subqueries. */
public final class RetrievalPlanParser {
    public static final String INVALID_STRUCTURE = "PLAN_INVALID_STRUCTURE";
    public static final String EMPTY_PLAN = "PLAN_EMPTY";
    public static final String TOO_MANY_SUBQUERIES = "PLAN_TOO_MANY_SUBQUERIES";
    public static final int MAX_QUERY_LENGTH = 2000;
    public static final int MAX_FACTS_PER_QUERY = 8;
    public static final int MAX_FACT_LENGTH = 500;
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private RetrievalPlanParser() {
    }

    public record Parsed(List<RetrievalPlan.QueryPlan> queries, boolean fallback, String fallbackReason) {
        public Parsed {
            queries = queries == null ? List.of() : List.copyOf(queries);
        }
    }

    public static Parsed parse(String output, String originalQuestion, int maxSubqueries) {
        if (maxSubqueries < 1) {
            throw new IllegalArgumentException("maxSubqueries must be positive");
        }
        String question = originalQuestion == null ? "" : originalQuestion.trim();
        if (output == null || output.isBlank()) {
            return fallback(question, INVALID_STRUCTURE);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(output);
        } catch (JsonProcessingException failure) {
            return fallback(question, INVALID_STRUCTURE);
        }
        if (root == null || !root.isObject() || !onlyFields(root, Set.of("subqueries"))) {
            return fallback(question, INVALID_STRUCTURE);
        }
        JsonNode subqueries = root.get("subqueries");
        String invalid = queryArrayFailure(subqueries, maxSubqueries);
        if (invalid != null) {
            return fallback(question, invalid);
        }
        List<RetrievalPlan.QueryPlan> parsed = new ArrayList<>();
        for (JsonNode node : subqueries) {
            RetrievalPlan.QueryPlan query = parseQuery(node);
            if (query == null) {
                return fallback(question, INVALID_STRUCTURE);
            }
            parsed.add(query);
        }
        return normalize(question, parsed, maxSubqueries);
    }

    private static String queryArrayFailure(JsonNode subqueries, int maximum) {
        if (subqueries == null || !subqueries.isArray() || subqueries.isEmpty()) {
            return EMPTY_PLAN;
        }
        return subqueries.size() > maximum ? TOO_MANY_SUBQUERIES : null;
    }

    public static Parsed fallback(String originalQuestion, String reason) {
        String question = originalQuestion == null ? "" : originalQuestion.trim();
        List<RetrievalPlan.QueryPlan> queries = question.isEmpty() ? List.of()
                : List.of(new RetrievalPlan.QueryPlan(question));
        return new Parsed(queries, true, reason);
    }

    private static Parsed normalize(String question, List<RetrievalPlan.QueryPlan> parsed,
            int maxSubqueries) {
        List<RetrievalPlan.QueryPlan> normalized = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        RetrievalPlan.QueryPlan original = parsed.stream()
                .filter(item -> item.query().equals(question)).findFirst()
                .orElse(question.isEmpty() ? null : new RetrievalPlan.QueryPlan(question));
        if (original != null && seen.add(original.query())) {
            normalized.add(original);
        }
        for (RetrievalPlan.QueryPlan item : parsed) {
            if (normalized.size() >= maxSubqueries) {
                break;
            }
            if (item.query().equals(question) || !seen.add(item.query())) {
                continue;
            }
            normalized.add(item);
        }
        if (normalized.isEmpty()) {
            return fallback(question, EMPTY_PLAN);
        }
        return new Parsed(normalized, false, null);
    }

    private static RetrievalPlan.QueryPlan parseQuery(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isTextual()) {
            String query = validText(node.asText(), MAX_QUERY_LENGTH);
            return query == null ? null : new RetrievalPlan.QueryPlan(query);
        }
        if (!node.isObject() || !onlyFields(node, Set.of("query", "facts"))) {
            return null;
        }
        JsonNode queryNode = node.get("query");
        if (queryNode == null || !queryNode.isTextual()) {
            return null;
        }
        String query = validText(queryNode.asText(), MAX_QUERY_LENGTH);
        if (query == null) {
            return null;
        }
        List<String> facts = parseFacts(node.get("facts"));
        return facts == null ? null : new RetrievalPlan.QueryPlan(query, facts);
    }

    private static List<String> parseFacts(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray() || node.size() > MAX_FACTS_PER_QUERY) {
            return null;
        }
        List<String> facts = new ArrayList<>();
        for (JsonNode fact : node) {
            if (!fact.isTextual()) {
                return null;
            }
            String value = validText(fact.asText(), MAX_FACT_LENGTH);
            if (value == null) {
                return null;
            }
            facts.add(value);
        }
        return facts;
    }

    private static String validText(String raw, int maxLength) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.isEmpty() || value.length() > maxLength ? null : value;
    }

    private static boolean onlyFields(JsonNode node, Set<String> allowed) {
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) {
                return false;
            }
        }
        return true;
    }
}
