package io.github.iy88.project2.qa.rag;

import java.util.List;
import java.util.Objects;

/** Retrieval options, optional plan and validated history vectors for one generation attempt. */
public record RetrievalContext(RetrievalOptions options, RetrievalPlan plan,
        List<HistoryVector> historyVectors, RetrievalTarget target) {
    public RetrievalContext {
        options = Objects.requireNonNull(options, "options");
        historyVectors = historyVectors == null ? List.of() : List.copyOf(historyVectors);
    }

    public static RetrievalContext defaults() {
        return new RetrievalContext(RetrievalOptions.defaults(), null, List.of(), null);
    }

    public static RetrievalContext of(RetrievalOptions options) {
        return new RetrievalContext(options, null, List.of(), null);
    }

    public static RetrievalContext of(RetrievalOptions options, RetrievalPlan plan,
            List<HistoryVector> historyVectors, RetrievalTarget target) {
        return new RetrievalContext(options, plan, historyVectors, target);
    }
}
