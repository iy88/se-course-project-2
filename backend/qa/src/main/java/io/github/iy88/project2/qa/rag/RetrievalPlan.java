package io.github.iy88.project2.qa.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Structured retrieval plan persisted by the PLAN stage; never contains raw model output. */
public record RetrievalPlan(String fingerprint, List<QueryPlan> queries, boolean fallback,
        String fallbackReason) {
    public RetrievalPlan {
        if (fingerprint == null || fingerprint.isBlank()) {
            throw new IllegalArgumentException("A retrieval plan requires its fingerprint");
        }
        queries = queries == null ? List.of() : List.copyOf(queries);
        if (fallbackReason != null && fallbackReason.isBlank()) {
            throw new IllegalArgumentException("A plan fallback reason must not be blank");
        }
    }

    public record QueryPlan(String query, List<String> facts) {
        public QueryPlan {
            if (query == null || query.isBlank()) {
                throw new IllegalArgumentException("A planned query must not be blank");
            }
            query = query.trim();
            List<String> normalized = new ArrayList<>();
            if (facts != null) {
                for (String fact : facts) {
                    if (fact == null || fact.isBlank()) {
                        throw new IllegalArgumentException("A planned fact must not be blank");
                    }
                    normalized.add(fact.trim());
                }
            }
            facts = List.copyOf(normalized);
        }

        public QueryPlan(String query) {
            this(query, List.of());
        }
    }

    public List<String> queryTexts() {
        return queries.stream().map(QueryPlan::query).toList();
    }

    public boolean hasQuery(String query) {
        Objects.requireNonNull(query, "query");
        return queries.stream().anyMatch(item -> item.query().equals(query.trim()));
    }
}
