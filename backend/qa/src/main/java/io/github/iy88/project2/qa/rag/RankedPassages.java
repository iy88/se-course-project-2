package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Passage;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionPassage;
import io.github.iy88.project2.qa.rag.RagPipeline.RerankScore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Validates provider scores against both passage kinds before applying one relevance cutoff. */
record RankedPassages(List<Passage> evidence, int weakExcluded) {
    static final RankedPassages EMPTY = new RankedPassages(List.of(), 0);

    RankedPassages {
        evidence = List.copyOf(evidence);
    }

    static RankedPassages fromScores(List<EvidenceSearchPort.Evidence> candidates, List<SectionPassage> sections,
            List<RerankScore> scores, RetrievalOptions options) {
        if (scores == null || scores.isEmpty()) {
            throw new RagException(RagException.RERANK_INVALID,
                    "Reranker returned no scores; recall order is not a rerank result");
        }
        Map<String, Passage> byId = new LinkedHashMap<>();
        sections.forEach(item -> byId.put(item.evidenceId(), item));
        for (EvidenceSearchPort.Evidence evidence : candidates) {
            byId.put(evidence.evidenceId(), evidence);
        }
        Map<String, Double> valid = new LinkedHashMap<>();
        for (RerankScore score : scores) {
            if (score == null || score.evidenceId() == null || !byId.containsKey(score.evidenceId())
                    || !Double.isFinite(score.score())) {
                throw new RagException(RagException.RERANK_INVALID,
                        "Reranker returned an invalid or unknown candidate");
            }
            if (valid.putIfAbsent(score.evidenceId(), score.score()) != null) {
                throw new RagException(RagException.RERANK_INVALID,
                        "Reranker returned a duplicate candidate score");
            }
        }
        List<Map.Entry<String, Double>> ordered = new ArrayList<>(valid.entrySet());
        ordered.sort(Comparator.comparingDouble((Map.Entry<String, Double> entry) ->
                entry.getValue()).reversed().thenComparing(Map.Entry::getKey));
        List<Passage> kept = new ArrayList<>();
        int weakExcluded = 0;
        for (Map.Entry<String, Double> entry : ordered) {
            if (options.rerankMinScore() != null && entry.getValue() < options.rerankMinScore()) {
                weakExcluded++;
            } else {
                kept.add(byId.get(entry.getKey()));
            }
        }
        return new RankedPassages(kept, weakExcluded);
    }
}
