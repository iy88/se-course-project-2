package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Channel;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelHit;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelResults;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Evidence;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Passage;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.RankedChannel;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionPassage;
import io.github.iy88.project2.qa.QaPorts;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-query BM25/kNN recall with rank-only RRF and retained query/channel provenance. */
final class HybridRetrieval {
    private static final int RRF_K = 60;

    private HybridRetrieval() {
    }

    @FunctionalInterface
    interface VectorLookup {
        float[] vector(String queryText);
    }

    record Retrieved(List<Evidence> candidates, List<SectionPassage> sections, Map<String, List<EvidenceSource>> sources) {
        Retrieved {
            sections = List.copyOf(sections);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            sources = sources == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(sources));
        }
    }

    static Retrieved retrieve(EvidenceSearchPort search, QaPorts.FrozenPath path, String question,
            EvidenceSearchPort.Scope scope, RagPipeline.Request request, VectorLookup lookup,
            RetrievalContext context) {
        return retrieveWithQueries(search, primaryQueries(path, question, request, context), question,
                scope, request, lookup, context);
    }

    static Retrieved retrieveExplicit(EvidenceSearchPort search, String question,
            EvidenceSearchPort.Scope scope, RagPipeline.Request request, List<String> queries,
            VectorLookup lookup, RetrievalContext context) {
        return retrieveWithQueries(search, queries == null ? List.of() : List.copyOf(queries), question,
                scope, request, lookup, context);
    }

    private static Retrieved retrieveWithQueries(EvidenceSearchPort search, List<String> primary,
            String question, EvidenceSearchPort.Scope scope, RagPipeline.Request request,
            VectorLookup lookup, RetrievalContext context) {
        if (primary.isEmpty()) {
            return new Retrieved(List.of(), List.of(), Map.of());
        }
        int limit = Math.min(100, Math.max(20, request.budget().maxEvidence() * 5));
        State state = new State();
        for (String queryText : primary) {
            float[] vector = lookup.vector(queryText);
            searchOne(search, scope, limit, state, queryText, vector, false, 1.0, question);
        }
        if (context.options().historyEnhancementActive() && context.target() != null) {
            searchHistory(search, scope, limit, state, context, question);
        }
        return state.finish();
    }

    private static List<String> primaryQueries(QaPorts.FrozenPath path, String question,
            RagPipeline.Request request, RetrievalContext context) {
        if (!request.retrievalQueries().isEmpty()) {
            return request.retrievalQueries();
        }
        if (path != null && path.effectiveQueryRewriteEnabled() && context.plan() != null
                && !context.plan().queries().isEmpty()) {
            List<String> queries = new ArrayList<>();
            if (!question.isBlank()) {
                queries.add(question);
            }
            for (String query : context.plan().queryTexts()) {
                if (!queries.contains(query)) {
                    queries.add(query);
                }
            }
            return List.copyOf(queries);
        }
        return question.isBlank() ? List.of() : List.of(question);
    }

    private static void searchHistory(EvidenceSearchPort search, EvidenceSearchPort.Scope scope, int limit,
            State state, RetrievalContext context, String question) {
        RetrievalTarget current = context.target();
        for (HistoryVector history : context.historyVectors()) {
            if (history == null || !matches(history, current)) {
                continue;
            }
            searchOne(search, scope, limit, state, history.queryText(), history.vector(), true,
                    context.options().historyVectorWeight(), question);
        }
    }

    private static boolean matches(HistoryVector history, RetrievalTarget current) {
        return current != null && current.equals(history.target())
                && history.vector().length == current.dimensions();
    }

    private static void searchOne(EvidenceSearchPort search, EvidenceSearchPort.Scope scope, int limit,
            State state, String queryText, float[] vector, boolean historical, double weight,
            String question) {
        validateVector(vector);
        EvidenceSearchPort.Query query = new EvidenceSearchPort.Query(queryText, vector, scope, limit);
        ChannelResults results = channels(search, query);
        for (var ranked : results.sections()) {
            if (historical && ranked.channel() == Channel.BM25) {
                continue;
            }
            int position = 0;
            for (var passage : ranked.hits()) {
                double contribution = weight / (RRF_K + ++position);
                state.accumulate(state.canonical(passage), passage, new EvidenceSource(queryText,
                        ranked.channel().name(), position, contribution, historical),
                        contribution, !historical && queryText.equals(question));
            }
        }
        for (RankedChannel ranked : results.channels()) {
            if (ranked == null) {
                throw unavailable("Evidence search returned no channel");
            }
            if (historical && ranked.channel() == Channel.BM25) {
                continue;
            }
            consume(state, ranked, queryText, historical, weight, question);
        }
    }

    private static ChannelResults channels(EvidenceSearchPort search, EvidenceSearchPort.Query query) {
        try {
            ChannelResults results = search.searchByChannel(query);
            if (results == null) {
                throw unavailable("Evidence search returned no result");
            }
            return results;
        } catch (EvidenceSearchPort.Unavailable failure) {
            throw new RagException(RagException.SEARCH_UNAVAILABLE,
                    failure.getMessage() == null ? "Evidence search is unavailable" : failure.getMessage(),
                    failure);
        } catch (RuntimeException failure) {
            throw new RagException(RagException.SEARCH_UNAVAILABLE,
                    "Evidence search is unavailable", failure);
        }
    }

    private static void consume(State state, RankedChannel ranked, String queryText, boolean historical,
            double weight, String question) {
        Set<String> seen = new HashSet<>();
        int position = 0;
        for (ChannelHit hit : ranked.hits()) {
            if (hit == null || hit.evidence() == null) {
                throw unavailable("Evidence search returned an empty candidate");
            }
            Evidence evidence = hit.evidence();
            if (!seen.add(evidence.evidenceId())) {
                continue;
            }
            position++;
            String canonical = state.canonical(evidence);
            double contribution = weight / (RRF_K + position);
            state.accumulate(canonical, evidence, new EvidenceSource(queryText,
                    ranked.channel().name(), position, contribution, historical),
                    contribution, !historical && queryText.equals(question));
        }
    }

    private static RagException unavailable(String message) {
        return new RagException(RagException.SEARCH_UNAVAILABLE, message);
    }

    private static void validateVector(float[] vector) {
        if (vector == null || vector.length == 0) {
            throw new RagException(RagException.QUERY_VECTOR_INVALID,
                    "Query embedding returned an empty vector");
        }
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new RagException(RagException.QUERY_VECTOR_INVALID,
                        "Query embedding returned a non-finite value");
            }
        }
    }

    private static final class State {
        private final Map<String, Accumulator> accumulators = new LinkedHashMap<>();
        private final Map<String, String> chunkCanonical = new HashMap<>();

        private String canonical(Passage evidence) {
            String chunk = evidence.scopeKey() + "\u0000" + evidence.chunkKey();
            return chunkCanonical.computeIfAbsent(chunk, ignored -> evidence.evidenceId());
        }

        private void accumulate(String canonical, Passage evidence, EvidenceSource source,
                double contribution, boolean original) {
            Accumulator accumulator = accumulators.computeIfAbsent(canonical,
                    ignored -> new Accumulator(canonical, evidence));
            accumulator.score += contribution;
            accumulator.sources.add(source);
            accumulator.original |= original;
        }

        private Retrieved finish() {
            List<Accumulator> ordered = new ArrayList<>(accumulators.values());
            ordered.sort(Comparator.comparingDouble((Accumulator item) -> item.score).reversed()
                    .thenComparing(item -> item.original, Comparator.reverseOrder())
                    .thenComparing(item -> item.canonical));
            List<Evidence> candidates = new ArrayList<>(ordered.size());
            List<SectionPassage> sections = new ArrayList<>();
            Map<String, List<EvidenceSource>> sources = new LinkedHashMap<>();
            for (Accumulator item : ordered) {
                if (item.evidence instanceof Evidence material) {
                    candidates.add(material);
                } else {
                    sections.add((SectionPassage) item.evidence);
                }
                sources.put(item.canonical, List.copyOf(item.sources));
            }
            return new Retrieved(candidates, sections, sources);
        }
    }

    private static final class Accumulator {
        private final String canonical;
        private final Passage evidence;
        private final List<EvidenceSource> sources = new ArrayList<>();
        private double score;
        private boolean original;

        private Accumulator(String canonical, Passage evidence) {
            this.canonical = canonical;
            this.evidence = evidence;
        }
    }
}
