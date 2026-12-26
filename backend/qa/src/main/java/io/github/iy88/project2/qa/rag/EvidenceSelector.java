package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Passage;
import io.github.iy88.project2.qa.QaPorts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Selects bounded evidence by planned fact coverage first and rerank order second. */
final class EvidenceSelector {
    private EvidenceSelector() {
    }

    static List<Passage> select(List<Passage> ranked, Map<String, List<EvidenceSource>> sources,
            RetrievalPlan plan, RagPipeline.Budget budget, TokenCounter tokenCounter) {
        Selection selection = new Selection(ranked, sources, budget, tokenCounter);
        if (plan != null) {
            selection.cover(requirements(plan));
        }
        selection.fillRemaining();
        return selection.result();
    }

    static List<String> missingFacts(List<RagEvidence> sent, RetrievalPlan plan) {
        return missingFacts(sent, plan, List.of());
    }

    static List<String> missingFacts(List<RagEvidence> sent, RetrievalPlan plan,
            List<? extends Passage> sections) {
        if (plan == null || plan.queries().isEmpty()) {
            return List.of();
        }
        List<RagEvidence> evidence = sent == null ? List.of() : sent;
        Set<String> missing = new LinkedHashSet<>();
        for (RetrievalPlan.QueryPlan query : plan.queries()) {
            for (String fact : query.facts()) {
                boolean covered = sections.stream().anyMatch(item -> coversFact(item, fact));
                for (RagEvidence item : evidence) {
                    if (item != null && containsFact(item.title(), item.text(), fact)) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    missing.add(fact);
                }
            }
        }
        return List.copyOf(missing);
    }

    static boolean coversFact(Passage evidence, String fact) {
        if (evidence == null) {
            return false;
        }
        return containsFact(evidence.title(), evidence.text(), fact);
    }

    private static boolean containsFact(String title, String text, String fact) {
        if (fact == null || fact.isBlank()) {
            return false;
        }
        String needle = normalize(fact);
        if (needle.isEmpty()) {
            return false;
        }
        String haystack = normalize(title) + "\n" + normalize(text);
        return haystack.contains(needle);
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    private static List<Requirement> requirements(RetrievalPlan plan) {
        List<Requirement> requirements = new ArrayList<>();
        for (RetrievalPlan.QueryPlan query : plan.queries()) {
            if (query.facts().isEmpty()) {
                requirements.add(new Requirement(query.query(), null));
            } else {
                for (String fact : query.facts()) {
                    requirements.add(new Requirement(query.query(), fact));
                }
            }
        }
        return List.copyOf(requirements);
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

    private record Requirement(String query, String fact) {
        boolean isFact() {
            return fact != null;
        }
    }

    private static final class Selection {
        private final List<Passage> ranked;
        private final Map<String, List<EvidenceSource>> sources;
        private final RagPipeline.Budget budget;
        private final TokenCounter tokenCounter;
        private final List<Passage> selected = new ArrayList<>();
        private final Set<String> selectedIds = new HashSet<>();
        private long usedTokens;

        private Selection(List<Passage> ranked, Map<String, List<EvidenceSource>> sources,
                RagPipeline.Budget budget, TokenCounter tokenCounter) {
            this.ranked = ranked == null ? List.of() : ranked;
            this.sources = sources == null ? Map.of() : sources;
            this.budget = budget;
            this.tokenCounter = tokenCounter == null ? null : tokenCounter;
            if (budget == null) {
                throw new IllegalArgumentException("An evidence budget is required");
            }
        }

        private void cover(List<Requirement> requirements) {
            for (Requirement requirement : requirements) {
                if (selected.size() >= budget.maxEvidence()) {
                    return;
                }
                if (alreadyCovered(requirements, requirement)) {
                    continue;
                }
                Passage best = bestCandidate(requirements, requirement);
                if (best != null) {
                    tryAdd(best);
                }
            }
        }

        private boolean alreadyCovered(List<Requirement> requirements, Requirement target) {
            for (Passage item : selected) {
                if (matches(item, target)) {
                    return true;
                }
            }
            return false;
        }

        private Passage bestCandidate(List<Requirement> requirements, Requirement target) {
            Passage best = null;
            int bestScore = -1;
            long remaining = budget.maxEvidenceTextTokens() - usedTokens;
            for (Passage evidence : ranked) {
                if (evidence == null || selectedIds.contains(evidence.evidenceId())
                        || !matches(evidence, target)) {
                    continue;
                }
                int score = 0;
                for (Requirement requirement : requirements) {
                    if (matches(evidence, requirement)) {
                        score++;
                    }
                }
                if (score > bestScore) {
                    long cost = textTokens(tokenCounter, evidence.text());
                    if (cost > remaining) {
                        continue;
                    }
                    best = evidence;
                    bestScore = score;
                }
            }
            return best;
        }

        private boolean matches(Passage evidence, Requirement requirement) {
            if (requirement.isFact()) {
                return coversFact(evidence, requirement.fact());
            }
            for (EvidenceSource source : sources.getOrDefault(evidence.evidenceId(), List.of())) {
                if (source != null && !source.historical()
                        && source.query().equals(requirement.query())) {
                    return true;
                }
            }
            return false;
        }

        private void fillRemaining() {
            for (Passage evidence : ranked) {
                if (selected.size() >= budget.maxEvidence()) {
                    return;
                }
                if (evidence == null || selectedIds.contains(evidence.evidenceId())) {
                    continue;
                }
                tryAdd(evidence);
            }
        }

        private AddResult tryAdd(Passage evidence) {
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

        private List<Passage> result() {
            return List.copyOf(selected);
        }
    }

    private enum AddResult { ADDED, SKIPPED, FULL }
}
