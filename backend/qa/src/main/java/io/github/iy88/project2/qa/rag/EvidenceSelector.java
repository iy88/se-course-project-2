package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Evidence;
import io.github.iy88.project2.qa.QaPorts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Selects bounded evidence by planned fact coverage first and rerank order second. */
final class EvidenceSelector {
    private EvidenceSelector() {
    }

    static List<Evidence> select(List<Evidence> ranked, Map<String, List<EvidenceSource>> sources,
            RetrievalPlan plan, RagPipeline.Budget budget, TokenCounter tokenCounter) {
        Selection selection = new Selection(ranked, sources, budget, tokenCounter);
        if (plan != null && sources != null && !sources.isEmpty()) {
            for (RetrievalPlan.QueryPlan query : plan.queries()) {
                selection.addCovering(query);
            }
        }
        selection.fillRemaining();
        return selection.result();
    }

    private static long textTokens(TokenCounter tokenCounter, String text) {
        try {
            TokenCounter.Count count = tokenCounter.countText(text == null ? "" : text);
            if (count == null || count.kind() == QaPorts.CountKind.UNAVAILABLE) {
                throw new RagException(RagException.CONTEXT_COUNT_UNAVAILABLE,
                        "Token counting returned no usable count");
            }
            return count.tokens();
        } catch (RagException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new RagException(RagException.CONTEXT_COUNT_UNAVAILABLE,
                    "Token counting is unavailable", failure);
        }
    }

    private static final class Selection {
        private final List<Evidence> ranked;
        private final Map<String, List<EvidenceSource>> sources;
        private final RagPipeline.Budget budget;
        private final TokenCounter tokenCounter;
        private final List<Evidence> selected = new ArrayList<>();
        private final Set<String> selectedIds = new HashSet<>();
        private long usedTokens;

        private Selection(List<Evidence> ranked, Map<String, List<EvidenceSource>> sources,
                RagPipeline.Budget budget, TokenCounter tokenCounter) {
            this.ranked = ranked == null ? List.of() : ranked;
            this.sources = sources == null ? Map.of() : sources;
            this.budget = budget;
            this.tokenCounter = tokenCounter;
        }

        private void addCovering(RetrievalPlan.QueryPlan query) {
            if (selected.size() >= budget.maxEvidence()) {
                return;
            }
            for (Evidence evidence : ranked) {
                if (evidence == null || selectedIds.contains(evidence.evidenceId())
                        || !covers(evidence, query)) {
                    continue;
                }
                AddResult added = tryAdd(evidence);
                if (added == AddResult.ADDED || added == AddResult.FULL) {
                    return;
                }
            }
        }

        private boolean covers(Evidence evidence, RetrievalPlan.QueryPlan query) {
            for (EvidenceSource source : sources.getOrDefault(evidence.evidenceId(), List.of())) {
                if (!source.historical() && source.query().equals(query.query())) {
                    return true;
                }
            }
            String text = evidence.text().toLowerCase(java.util.Locale.ROOT);
            for (String fact : query.facts()) {
                if (text.contains(fact.toLowerCase(java.util.Locale.ROOT))) {
                    return true;
                }
            }
            return false;
        }

        private void fillRemaining() {
            for (Evidence evidence : ranked) {
                if (selected.size() >= budget.maxEvidence()) {
                    return;
                }
                if (evidence == null || selectedIds.contains(evidence.evidenceId())) {
                    continue;
                }
                tryAdd(evidence);
            }
        }

        private AddResult tryAdd(Evidence evidence) {
            if (selected.size() >= budget.maxEvidence()) {
                return AddResult.FULL;
            }
            if (selectedIds.contains(evidence.evidenceId())) {
                return AddResult.SKIPPED;
            }
            long cost = textTokens(tokenCounter, evidence.text());
            if (usedTokens + cost > budget.maxEvidenceTextTokens()) {
                return AddResult.SKIPPED;
            }
            usedTokens += cost;
            selected.add(evidence);
            selectedIds.add(evidence.evidenceId());
            return AddResult.ADDED;
        }

        private List<Evidence> result() {
            return List.copyOf(selected);
        }
    }

    private enum AddResult { ADDED, SKIPPED, FULL }
}
