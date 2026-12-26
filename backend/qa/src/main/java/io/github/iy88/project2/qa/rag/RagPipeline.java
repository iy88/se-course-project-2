package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Passage;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionPassage;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * QA RAG entry point. It reuses I02 retrieval, verifies and reranks candidates, selects evidence and
 * inline media within budgets, then builds the multimodal model messages and enforces context limits.
 * Query embeddings and reranking are supplied by callbacks so model attempts and budgets stay with
 * the generation orchestrator.
 */
public final class RagPipeline {
    private final EvidenceSearchPort evidenceSearch;
    private final QaMediaPort mediaPort;
    private final TokenCounter tokenCounter;
    private final ContextMeter meter;
    private final ContextBuilder contextBuilder = new ContextBuilder();
    private final PromptAssembler promptAssembler = new PromptAssembler();
    private final Clock clock;
    private final PromptHistory prompts;

    public RagPipeline(EvidenceSearchPort evidenceSearch, QaMediaPort mediaPort,
            TokenCounter tokenCounter) {
        this(evidenceSearch, mediaPort, tokenCounter, Clock.systemUTC());
    }

    public RagPipeline(EvidenceSearchPort evidenceSearch, QaMediaPort mediaPort,
            TokenCounter tokenCounter, Clock clock) {
        this(evidenceSearch, mediaPort, tokenCounter, clock, null);
    }

    public RagPipeline(EvidenceSearchPort evidenceSearch, QaMediaPort mediaPort,
            TokenCounter tokenCounter, Clock clock, PromptHistory.Reader history) {
        this.prompts = history == null ? null : new PromptHistory(history, mediaPort);
        this.evidenceSearch = Objects.requireNonNull(evidenceSearch, "evidenceSearch");
        this.mediaPort = Objects.requireNonNull(mediaPort, "mediaPort");
        this.tokenCounter = Objects.requireNonNull(tokenCounter, "tokenCounter");
        this.meter = new ContextMeter(tokenCounter);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public record ModelLimits(int contextLimitTokens, int inputLimitTokens, int maxOutputTokens) {
        public ModelLimits {
            if (contextLimitTokens < 1 || inputLimitTokens < 1 || maxOutputTokens < 1) {
                throw new IllegalArgumentException("Model limits must be positive");
            }
            if (maxOutputTokens > contextLimitTokens) {
                throw new IllegalArgumentException("Maximum output cannot exceed the context limit");
            }
        }

        public long effectiveInputLimitTokens() {
            // The output ceiling shrinks with available context, leaving room for at least one token.
            return Math.min(inputLimitTokens, (long) contextLimitTokens - 1);
        }
    }

    public record Budget(int maxEvidence, int maxEvidenceTextTokens, int maxMediaItems,
            long maxMediaItemBytes, long maxMediaTotalBytes) {
        public Budget {
            if (maxEvidence < 1 || maxEvidence > 20) {
                throw new IllegalArgumentException("Evidence count must be between 1 and 20");
            }
            if (maxEvidenceTextTokens < 1) {
                throw new IllegalArgumentException("Evidence text token budget must be positive");
            }
            if (maxMediaItems < 0 || maxMediaItemBytes < 0 || maxMediaTotalBytes < 0) {
                throw new IllegalArgumentException("Media budgets must not be negative");
            }
        }

        public static Budget defaults() {
            return new Budget(4, 4000, 8, 5L * 1024 * 1024, 12L * 1024 * 1024);
        }
    }

    public record Request(UUID sessionId, String systemPrompt, ModelLimits limits,
            List<String> retrievalQueries, Budget budget) {
        public Request {
            if (sessionId == null) {
                throw new IllegalArgumentException("A generation request requires its session ID");
            }
            if (systemPrompt == null) {
                throw new IllegalArgumentException("A system prompt is required");
            }
            if (limits == null || budget == null) {
                throw new IllegalArgumentException("Model limits and a RAG budget are required");
            }
            retrievalQueries = retrievalQueries == null ? List.of() : new ArrayList<>(retrievalQueries);
            for (String query : retrievalQueries) {
                if (query == null || query.isBlank()) {
                    throw new IllegalArgumentException("Retrieval queries must not be blank");
                }
            }
            retrievalQueries = List.copyOf(retrievalQueries);
        }

        public Request(UUID sessionId, String systemPrompt, ModelLimits limits) {
            this(sessionId, systemPrompt, limits, List.of(), Budget.defaults());
        }

        public Request(UUID sessionId, String systemPrompt, ModelLimits limits, Budget budget) {
            this(sessionId, systemPrompt, limits, List.of(), budget);
        }

        public Request(UUID sessionId, String systemPrompt, ModelLimits limits,
                List<String> retrievalQueries) {
            this(sessionId, systemPrompt, limits, retrievalQueries, Budget.defaults());
        }
    }

    @FunctionalInterface
    public interface QueryEmbedder {
        float[] embed(String query);
    }

    public record RerankCandidate(String evidenceId, String title, String text) { }

    public record RerankScore(String evidenceId, double score) { }

    @FunctionalInterface
    public interface Reranker {
        List<RerankScore> rerank(String query, List<RerankCandidate> candidates);
    }

    @FunctionalInterface
    public interface EvidenceGate {
        void beforeRerank(EvidenceSearchPort.Revalidation evidence);
    }

    public enum EvidenceStatus { STRONG, WEAK_RELEVANCE, EMPTY }

    public record QueryVector(String query, float[] vector) {
        public QueryVector {
            if (query == null || query.isBlank()) {
                throw new IllegalArgumentException("A query vector requires its query text");
            }
            if (vector == null) {
                throw new IllegalArgumentException("A query vector requires its vector");
            }
            for (float value : vector) {
                if (!Float.isFinite(value)) {
                    throw new IllegalArgumentException("A query vector must contain finite values");
                }
            }
            vector = vector.clone();
        }

        @Override
        public float[] vector() {
            return vector.clone();
        }
    }

    public record RetrievalCandidates(List<EvidenceSearchPort.Evidence> candidates,
            Map<String, List<EvidenceSource>> sources, List<SectionPassage> sections) {
        public RetrievalCandidates(List<EvidenceSearchPort.Evidence> candidates, Map<String, List<EvidenceSource>> sources) {
            this(candidates, sources, List.of());
        }

        public RetrievalCandidates {
            sections = List.copyOf(sections);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            sources = sources == null ? Map.of() : Map.copyOf(sources);
        }
    }

    public record Outcome(List<RagMessage> messages, List<RagEvidence> evidence,
            List<QaMediaPort.InlineMedia> images, List<QaMediaPort.MissingMedia> missingMedia,
            QaViews.ContextUsage contextUsage, boolean generalKnowledgeOnly,
            EvidenceStatus evidenceStatus, List<String> uncoveredFacts, List<SectionRef> sections) {
        public Outcome {
            sections = List.copyOf(sections);
            messages = List.copyOf(messages);
            evidence = List.copyOf(evidence);
            images = List.copyOf(images);
            missingMedia = List.copyOf(missingMedia);
            if (contextUsage == null) {
                throw new IllegalArgumentException("A context usage projection is required");
            }
            if (evidenceStatus == null) {
                throw new IllegalArgumentException("An evidence status is required");
            }
            uncoveredFacts = uncoveredFacts == null ? List.of() : List.copyOf(uncoveredFacts);
        }

        public Outcome(List<RagMessage> messages, List<RagEvidence> evidence,
                List<QaMediaPort.InlineMedia> images, List<QaMediaPort.MissingMedia> missingMedia,
                QaViews.ContextUsage contextUsage, boolean generalKnowledgeOnly,
                EvidenceStatus evidenceStatus) {
            this(messages, evidence, images, missingMedia, contextUsage, generalKnowledgeOnly,
                    evidenceStatus, List.of(), List.of());
        }

        public Outcome(List<RagMessage> messages, List<RagEvidence> evidence,
                List<QaMediaPort.InlineMedia> images, List<QaMediaPort.MissingMedia> missingMedia,
                QaViews.ContextUsage contextUsage, boolean generalKnowledgeOnly) {
            this(messages, evidence, images, missingMedia, contextUsage, generalKnowledgeOnly,
                    evidence == null || evidence.isEmpty() ? EvidenceStatus.EMPTY : EvidenceStatus.STRONG);
        }
    }

    public Outcome prepare(QaPorts.FrozenPath path, Request request, QueryEmbedder queryEmbedder,
            Reranker reranker) {
        return prepare(path, request, queryEmbedder, reranker, evidence -> { });
    }

    public Outcome prepare(QaPorts.FrozenPath path, Request request, QueryEmbedder queryEmbedder,
            Reranker reranker, EvidenceGate rerankGate) {
        return prepare(path, request, queryEmbedder, reranker, rerankGate, RetrievalContext.defaults());
    }

    public Outcome prepare(QaPorts.FrozenPath path, Request request, QueryEmbedder queryEmbedder,
            Reranker reranker, EvidenceGate rerankGate, RetrievalContext context) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(queryEmbedder, "queryEmbedder");
        Objects.requireNonNull(reranker, "reranker");
        Objects.requireNonNull(rerankGate, "rerankGate");
        Objects.requireNonNull(context, "context");
        SplitPath split = splitPath(path);
        EvidenceSearchPort.Scope scope = scopeFor(path.origin());
        String question = split.current().text() == null ? "" : split.current().text();
        HybridRetrieval.VectorLookup lookup = query -> embed(queryEmbedder, query);
        HybridRetrieval.Retrieved retrieved = HybridRetrieval.retrieve(evidenceSearch, path, question,
                scope, request, lookup, context);
        String rerankQuestion = rerankQuestion(question, request, context);
        Ranked ranked = rerank(rerankQuestion, retrieved.candidates(), retrieved.sections(),
                reranker, scope, rerankGate, context.options());
        return complete(path, request, split, question, ranked, context.plan(), retrieved.sources());
    }

    /**
     * Builds generation messages from the restored rerank batch without issuing another search.
     * The persisted rerank fingerprint binds restored reference order, identity and content.
     */
    public Outcome prepareFromCandidates(QaPorts.FrozenPath path, Request request,
            List<EvidenceSearchPort.Evidence> candidates, Reranker reranker) {
        return prepareFromCandidates(path, request, candidates, reranker, evidence -> { });
    }

    public Outcome prepareFromCandidates(QaPorts.FrozenPath path, Request request,
            List<EvidenceSearchPort.Evidence> candidates, Reranker reranker,
            EvidenceGate rerankGate) {
        return prepareFromCandidates(path, request, candidates, reranker, rerankGate,
                RetrievalContext.defaults(), Map.of());
    }

    public Outcome prepareFromCandidates(QaPorts.FrozenPath path, Request request,
            List<EvidenceSearchPort.Evidence> candidates, Reranker reranker,
            EvidenceGate rerankGate, RetrievalContext context,
            Map<String, List<EvidenceSource>> sources) {
        return prepareFromCandidates(path, request, candidates, reranker, rerankGate, context, sources, List.of());
    }

    public Outcome prepareFromCandidates(QaPorts.FrozenPath path, Request request,
            List<EvidenceSearchPort.Evidence> candidates, Reranker reranker,
            EvidenceGate rerankGate, RetrievalContext context, Map<String, List<EvidenceSource>> sources,
            List<SectionPassage> sections) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(reranker, "reranker");
        Objects.requireNonNull(rerankGate, "rerankGate");
        Objects.requireNonNull(context, "context");
        SplitPath split = splitPath(path);
        EvidenceSearchPort.Scope scope = scopeFor(path.origin());
        String question = split.current().text() == null ? "" : split.current().text();
        List<EvidenceSearchPort.Evidence> restored = List.copyOf(candidates);
        String rerankQuestion = rerankQuestion(question, request, context);
        Ranked ranked = rerank(rerankQuestion, restored, sections, reranker, scope, rerankGate, context.options());
        return complete(path, request, split, question, ranked, context.plan(),
                sources == null ? Map.of() : sources);
    }

    /** Runs the hybrid recall with query vectors already persisted by the embedding stage. */
    public RetrievalCandidates retrieveCandidates(QaPorts.FrozenPath path, Request request,
            List<QueryVector> vectors, RetrievalContext context) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(vectors, "vectors");
        Objects.requireNonNull(context, "context");
        SplitPath split = splitPath(path);
        EvidenceSearchPort.Scope scope = scopeFor(path.origin());
        String question = split.current().text() == null ? "" : split.current().text();
        Map<String, float[]> byQuery = new HashMap<>();
        for (QueryVector item : vectors) {
            if (item != null) {
                byQuery.putIfAbsent(item.query(), item.vector());
            }
        }
        HybridRetrieval.VectorLookup lookup = query -> {
            float[] vector = byQuery.get(query);
            if (vector == null) {
                throw new RagException(RagException.QUERY_VECTOR_INVALID,
                        "A planned query vector is missing");
            }
            return vector;
        };
        HybridRetrieval.Retrieved retrieved = HybridRetrieval.retrieve(evidenceSearch, path, question,
                scope, request, lookup, context);
        return new RetrievalCandidates(retrieved.candidates(), retrieved.sources(), retrieved.sections());
    }

    public List<SectionPassage> restoreSections(QaPorts.FrozenPath path, List<SectionRef> refs) {
        if (refs.isEmpty()) {
            return List.of();
        }
        try {
            var restored = evidenceSearch.restoreSections(scopeFor(path.origin()), refs);
            if (!restored.stream().map(SectionPassage::ref).toList().equals(refs)) {
                throw new RagException(RagException.SEARCH_UNAVAILABLE, "Course passage identity changed");
            }
            return restored;
        } catch (RuntimeException failure) {
            throw new RagException(RagException.SEARCH_UNAVAILABLE, "Course passage restore failed", failure);
        }
    }

    /** Restores the exact persisted rerank candidate batch from its identity references. */
    public List<EvidenceSearchPort.Evidence> restoreCandidates(List<CandidateRef> refs) {
        Objects.requireNonNull(refs, "refs");
        if (refs.isEmpty()) {
            return List.of();
        }
        List<EvidenceSearchPort.Evidence> restored;
        try {
            restored = evidenceSearch.restore(List.copyOf(refs));
        } catch (EvidenceSearchPort.Unavailable failure) {
            throw new RagException(RagException.SEARCH_UNAVAILABLE,
                    failure.getMessage() == null ? "Evidence restore is unavailable"
                            : failure.getMessage(), failure);
        } catch (RuntimeException failure) {
            throw new RagException(RagException.SEARCH_UNAVAILABLE,
                    "Evidence restore is unavailable", failure);
        }
        if (restored == null) {
            throw new RagException(RagException.SEARCH_UNAVAILABLE,
                    "Evidence restore returned no result");
        }
        return List.copyOf(restored);
    }

    private Outcome complete(QaPorts.FrozenPath path, Request request, SplitPath split,
            String question, Ranked ranked, RetrievalPlan plan,
            Map<String, List<EvidenceSource>> sources) {
        var passages = EvidenceSelector.select(ranked.evidence(), sources, prioritize(plan, question),
                request.budget(), tokenCounter);
        var sections = passages.stream().filter(SectionPassage.class::isInstance)
                .map(SectionPassage.class::cast).toList();
        List<RagEvidence> selected = selectEvidence(passages, sources);
        var prefix = prompts == null ? new PromptHistory.Prefix(List.of(), List.of(), split.history())
                : prompts.restore(path.ownerId(), request.sessionId(), split.history(), request.budget(), clock.instant());
        var suffix = new SplitPath(split.current(), prefix.suffix());
        AttachmentCollection attachments = collectAttachments(suffix);
        MediaResult media = prepareMedia(path, request, selected, attachments, prefix.images());
        RagMediaBinding.Binding binding = RagMediaBinding.bind(selected, media.images(), media.missing());
        List<RagEvidence> sentEvidence = binding.evidence();
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>(media.missing());
        missing.addAll(binding.addedMissing());
        PromptMedia promptMedia = new PromptMedia(attachments.owners(), attachments.valid(),
                media.images(), media.textSegments(), missing);
        List<QaMediaPort.InlineMedia> images = new ArrayList<>(prefix.images());
        images.addAll(promptMedia.images());
        OriginContext origin = contextBuilder.origin(path.origin());
        RagContext rag = contextBuilder.rag(sentEvidence, RagMediaBinding.evidenceImageNumbers(
                sentEvidence, promptMedia.images(), prefix.images().size()));
        boolean empty = sentEvidence.isEmpty() && sections.isEmpty();
        EvidenceStatus status = empty
                ? (ranked.weakExcluded() > 0 ? EvidenceStatus.WEAK_RELEVANCE : EvidenceStatus.EMPTY)
                : EvidenceStatus.STRONG;
        List<String> uncoveredFacts = EvidenceSelector.missingFacts(sentEvidence, plan, sections);
        List<RagMessage> messages = promptAssembler.append(prefix.messages(), prefix.suffix(),
                question, origin,
                promptMedia.attachments(contextBuilder, attachments.filenames(), prefix.images().size()), rag, status,
                uncoveredFacts, promptMedia.evidence(contextBuilder), sections);
        QaViews.ContextUsage usage = meter.enforce(messages, request.limits());
        return new Outcome(List.copyOf(messages), sentEvidence, images, List.copyOf(missing),
                usage, empty, status, uncoveredFacts, sections.stream().map(SectionPassage::ref).toList());
    }

    /** Builds the exact evidence revalidation request for the model generation request. */
    public EvidenceSearchPort.Revalidation generationRevalidation(QaPorts.FrozenPath path,
            List<RagEvidence> evidence) {
        Objects.requireNonNull(evidence, "evidence");
        return new EvidenceSearchPort.Revalidation(scopeFor(path.origin()),
                evidence.stream().map(RagPipeline::toRevalidationEvidence).toList());
    }

    public EvidenceSearchPort.ValidationResult lockEvidenceInTx(
            EvidenceSearchPort.Revalidation request) {
        return evidenceSearch.lockEvidenceInTx(request);
    }

    public EvidenceSearchPort.ValidationResult validateLockedEvidenceInTx(
            EvidenceSearchPort.Revalidation request) {
        return evidenceSearch.validateLockedEvidenceInTx(request);
    }

    public QaViews.ContextUsage currentPathUsage(QaPorts.FrozenPath path, String systemPrompt,
            ModelLimits limits) {
        return meter.measureCurrentPath(path, systemPrompt, limits);
    }

    public QaViews.ContextUsage measureFinal(List<RagMessage> messages, ModelLimits limits) {
        return meter.enforce(messages, limits);
    }

    private static float[] embed(QueryEmbedder embedder, String query) {
        try {
            return embedder.embed(query);
        } catch (RagException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new RagException(RagException.QUERY_VECTOR_INVALID,
                    "Query embedding is unavailable", failure);
        }
    }

    private static String rerankQuestion(String question, Request request, RetrievalContext context) {
        if (!question.isBlank()) {
            return question;
        }
        if (!request.retrievalQueries().isEmpty()) {
            return request.retrievalQueries().getFirst();
        }
        if (context.plan() != null && !context.plan().queries().isEmpty()) {
            return context.plan().queries().getFirst().query();
        }
        return "";
    }

    private record Ranked(List<Passage> evidence, int weakExcluded) {
        private static final Ranked EMPTY = new Ranked(List.of(), 0);

        private Ranked {
            evidence = List.copyOf(evidence);
        }
    }

    private static Ranked rerank(String question,
            List<EvidenceSearchPort.Evidence> candidates, List<SectionPassage> sections, Reranker reranker,
            EvidenceSearchPort.Scope scope, EvidenceGate gate, RetrievalOptions options) {
        if (candidates.isEmpty() && sections.isEmpty()) {
            return Ranked.EMPTY;
        }
        List<RerankCandidate> request = candidatesForRerank(candidates, sections);
        gate.beforeRerank(revalidationForRerank(scope, candidates, sections));
        List<RerankScore> scores;
        try {
            scores = reranker.rerank(question, request);
        } catch (RuntimeException failure) {
            throw new RagException(RagException.RERANK_UNAVAILABLE, "Reranking is unavailable", failure);
        }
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
        return new Ranked(kept, weakExcluded);
    }

    public static String currentQuestion(QaPorts.FrozenPath path) {
        String text = splitPath(path).current().text();
        return text == null ? "" : text;
    }

    public static List<RerankCandidate> candidatesForRerank(List<EvidenceSearchPort.Evidence> candidates) {
        return candidatesForRerank(candidates, List.of());
    }

    public static List<RerankCandidate> candidatesForRerank(List<EvidenceSearchPort.Evidence> candidates,
            List<SectionPassage> sections) {
        return java.util.stream.Stream.<Passage>concat(candidates.stream(), sections.stream())
                .map(evidence -> new RerankCandidate(evidence.evidenceId(), evidence.title(),
                        evidence.text()))
                .toList();
    }

    public static EvidenceSearchPort.Revalidation retrieveForRerank(EvidenceSearchPort search,
            QaPorts.FrozenPath path, Request request, float[] vector) {
        String question = currentQuestion(path);
        var scope = scopeFor(path.origin());
        List<String> queries = question.isBlank() ? List.of() : List.of(question);
        HybridRetrieval.Retrieved found = HybridRetrieval.retrieveExplicit(search, question, scope,
                request, queries, ignored -> vector, RetrievalContext.defaults());
        return revalidationForRerank(scope, found.candidates(), found.sections());
    }

    /** Builds the rerank-stage evidence revalidation from already retrieved candidates. */
    public static EvidenceSearchPort.Revalidation rerankRevalidation(QaPorts.FrozenPath path,
            List<EvidenceSearchPort.Evidence> candidates) {
        return rerankRevalidation(path, candidates, List.of());
    }

    public static EvidenceSearchPort.Revalidation rerankRevalidation(QaPorts.FrozenPath path,
            List<EvidenceSearchPort.Evidence> candidates, List<SectionPassage> sections) {
        return revalidationForRerank(scopeFor(path.origin()), candidates, sections);
    }

    private static EvidenceSearchPort.Revalidation revalidationForRerank(
            EvidenceSearchPort.Scope scope, List<EvidenceSearchPort.Evidence> candidates, List<SectionPassage> sections) {
        List<EvidenceSearchPort.Evidence> sent = new ArrayList<>(candidates.size());
        for (EvidenceSearchPort.Evidence evidence : candidates) {
            sent.add(new EvidenceSearchPort.Evidence(evidence.evidenceId(), evidence.materialId(),
                    evidence.materialVersionId(), evidence.materialFileId(), evidence.chunkKey(),
                    evidence.scopeKey(), evidence.modelGeneration(), evidence.publicationEpoch(),
                    evidence.sourceRevision(), evidence.locator(), evidence.text(), List.of(),
                    evidence.rank(), evidence.title()));
        }
        return new EvidenceSearchPort.Revalidation(scope, sent, sections.stream().map(SectionPassage::ref).toList());
    }

    private static EvidenceSearchPort.Evidence toRevalidationEvidence(RagEvidence evidence) {
        QaPorts.Locator locator = evidence.locator();
        return new EvidenceSearchPort.Evidence(evidence.evidenceId(), evidence.materialId(),
                evidence.materialVersionId(), evidence.materialFileId(), evidence.chunkKey(),
                evidence.scopeKey(), evidence.modelGeneration(), evidence.publicationEpoch(),
                evidence.sourceRevision(), new EvidenceSearchPort.Locator(locator.unitRef(),
                        locator.start(), locator.end()), evidence.text(), evidence.mediaRefs(),
                evidence.rank(), evidence.title());
    }

    private List<RagEvidence> selectEvidence(List<Passage> passages, Map<String, List<EvidenceSource>> sources) {
        var selected = passages.stream().filter(EvidenceSearchPort.Evidence.class::isInstance)
                .map(EvidenceSearchPort.Evidence.class::cast).toList();
        List<RagEvidence> result = new ArrayList<>(selected.size());
        for (int index = 0; index < selected.size(); index++) {
            EvidenceSearchPort.Evidence evidence = selected.get(index);
            result.add(toEvidence(evidence, index + 1,
                    sources == null ? List.of() : sources.getOrDefault(evidence.evidenceId(), List.of())));
        }
        return List.copyOf(result);
    }

    private static RetrievalPlan prioritize(RetrievalPlan plan, String question) {
        if (plan == null || question == null || question.isBlank()) {
            return plan;
        }
        List<RetrievalPlan.QueryPlan> ordered = new ArrayList<>();
        for (RetrievalPlan.QueryPlan query : plan.queries()) {
            if (query.query().equals(question)) {
                ordered.add(query);
            }
        }
        for (RetrievalPlan.QueryPlan query : plan.queries()) {
            if (!query.query().equals(question)) {
                ordered.add(query);
            }
        }
        return new RetrievalPlan(plan.fingerprint(), ordered, plan.fallback(), plan.fallbackReason());
    }

    private RagEvidence toEvidence(EvidenceSearchPort.Evidence evidence, int rank,
            List<EvidenceSource> sources) {
        EvidenceSearchPort.Locator locator = evidence.locator();
        return new RagEvidence(evidence.evidenceId(), evidence.materialId(), evidence.materialVersionId(),
                evidence.materialFileId(), evidence.chunkKey(), evidence.scopeKey(),
                evidence.modelGeneration(), evidence.publicationEpoch(), evidence.sourceRevision(),
                new QaPorts.Locator(locator.unitRef(), locator.start(), locator.end()), evidence.text(),
                evidence.mediaRefs(), rank, evidence.title(), sources);
    }

    private AttachmentCollection collectAttachments(SplitPath split) {
        List<ContextBuilder.AttachmentInput> valid = new ArrayList<>();
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>();
        Map<UUID, String> filenames = new LinkedHashMap<>();
        Map<UUID, Integer> owners = new LinkedHashMap<>();
        Instant now = clock.instant();
        for (int index = 0; index < split.history().size(); index++) {
            QaPorts.FrozenMessage message = split.history().get(index);
            if ("USER".equalsIgnoreCase(message.role())) {
                collectMessageAttachments(message, index, AttachmentContext.Provenance.HISTORY,
                        owners, valid, missing, filenames, now);
            }
        }
        collectMessageAttachments(split.current(), split.history().size(),
                AttachmentContext.Provenance.CURRENT_USER, owners, valid, missing, filenames, now);
        // Re-selecting an attachment gives it current-turn budget priority, but it stays
        // at its first occurrence in the prompt and is read only once.
        Map<UUID, Integer> priority = new LinkedHashMap<>();
        if (split.current().attachments() != null) {
            for (var ref : split.current().attachments()) {
                if (ref != null && ref.attachmentId() != null) {
                    priority.putIfAbsent(ref.attachmentId(), priority.size());
                }
            }
        }
        List<ContextBuilder.AttachmentInput> budgetOrder = valid.stream().sorted(Comparator.comparingInt(
                item -> priority.getOrDefault(item.ref().attachmentId(), priority.size()))).toList();
        return new AttachmentCollection(List.copyOf(valid), budgetOrder, List.copyOf(missing),
                Map.copyOf(filenames), Map.copyOf(owners));
    }

    private static void collectMessageAttachments(QaPorts.FrozenMessage message, int index,
            AttachmentContext.Provenance provenance, Map<UUID, Integer> owners,
            List<ContextBuilder.AttachmentInput> valid, List<QaMediaPort.MissingMedia> missing,
            Map<UUID, String> filenames, Instant now) {
        if (message.attachments() == null) {
            return;
        }
        for (QaPorts.AttachmentRef ref : message.attachments()) {
            if (ref == null || ref.attachmentId() == null
                    || owners.putIfAbsent(ref.attachmentId(), index) != null) {
                continue;
            }
            if (ref.filename() != null && !ref.filename().isBlank()) {
                filenames.put(ref.attachmentId(), ref.filename());
            }
            if (!ref.available()) {
                missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, null,
                        "ATTACHMENT_UNAVAILABLE"));
                continue;
            }
            if (ref.expiresAt() != null && !ref.expiresAt().isAfter(now)) {
                missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, null,
                        "ATTACHMENT_EXPIRED"));
                continue;
            }
            valid.add(new ContextBuilder.AttachmentInput(ref, provenance));
        }
    }

    private MediaResult prepareMedia(QaPorts.FrozenPath path, Request request,
            List<RagEvidence> selected, AttachmentCollection attachments, List<QaMediaPort.InlineMedia> prior) {
        Budget budget = request.budget();
        long priorBytes = prior.stream().mapToLong(image -> image.content().length).sum();
        QaMediaPort.MediaBudget fullBudget = new QaMediaPort.MediaBudget(budget.maxMediaItems() - prior.size(),
                budget.maxMediaItemBytes(), budget.maxMediaTotalBytes() - priorBytes);
        MediaResult result = new MediaResult(List.of(), List.of(), attachments.missing());
        if (!attachments.valid().isEmpty()) {
            List<QaPorts.AttachmentRef> refs = attachments.budgetOrder().stream()
                    .map(ContextBuilder.AttachmentInput::ref).toList();
            QaMediaPort.PreparedMedia prepared = callMedia(() ->
                    mediaPort.readForGeneration(path.ownerId(), request.sessionId(), refs,
                            fullBudget));
            result = acceptMedia(orderAttachmentMedia(prepared, attachments.budgetOrder()), fullBudget,
                    result);
        }
        if (selected.isEmpty()) {
            return result;
        }
        int usedCount = result.images().size();
        long usedBytes = result.images().stream().mapToLong(image -> image.content().length).sum();
        int remainingItems = fullBudget.maxItems() - usedCount;
        long remainingBytes = fullBudget.maxTotalBytes() - usedBytes;
        if (remainingItems <= 0 || remainingBytes <= 0) {
            List<QaMediaPort.MissingMedia> missing = new ArrayList<>(result.missing());
            for (RagEvidence evidence : selected) {
                if (!evidence.mediaRefs().isEmpty()) {
                    missing.add(new QaMediaPort.MissingMedia(null, evidence.evidenceId(),
                            evidence.mediaRefs().getFirst().mediaId(), "MEDIA_BUDGET_EXCEEDED"));
                }
            }
            return new MediaResult(result.images(), result.textSegments(), List.copyOf(missing));
        }
        List<QaMediaPort.EvidenceLocator> locators = selected.stream()
                .map(evidence -> new QaMediaPort.EvidenceLocator(evidence.evidenceId(),
                        evidence.materialId(), evidence.materialVersionId(),
                        evidence.materialFileId(), evidence.locator()))
                .toList();
        QaMediaPort.MediaBudget remaining = new QaMediaPort.MediaBudget(remainingItems,
                budget.maxMediaItemBytes(), remainingBytes);
        QaMediaPort.PreparedMedia prepared = callMedia(() ->
                mediaPort.readForEvidence(path.ownerId(), locators, remaining));
        return acceptMedia(prepared, fullBudget, result);
    }

    private static QaMediaPort.PreparedMedia orderAttachmentMedia(
            QaMediaPort.PreparedMedia prepared, List<ContextBuilder.AttachmentInput> valid) {
        Map<UUID, Integer> order = new LinkedHashMap<>();
        for (int index = 0; index < valid.size(); index++) {
            order.put(valid.get(index).ref().attachmentId(), index);
        }
        List<QaMediaPort.InlineMedia> images = new ArrayList<>();
        for (QaMediaPort.InlineMedia image : prepared.images()) {
            if (image == null) {
                continue;
            }
            if (image.attachmentId() != null && !order.containsKey(image.attachmentId())) {
                continue;
            }
            images.add(image);
        }
        images.sort(Comparator.comparingInt(image -> image.attachmentId() == null ? order.size()
                : order.getOrDefault(image.attachmentId(), order.size())));
        List<QaMediaPort.TextSegment> segments = new ArrayList<>();
        for (QaMediaPort.TextSegment segment : prepared.textSegments()) {
            if (segment != null && (segment.attachmentId() == null
                    || order.containsKey(segment.attachmentId()))) {
                segments.add(segment);
            }
        }
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>();
        for (QaMediaPort.MissingMedia item : prepared.missing()) {
            if (item != null && (item.attachmentId() == null
                    || order.containsKey(item.attachmentId()))) {
                missing.add(item);
            }
        }
        return new QaMediaPort.PreparedMedia(images, segments, missing);
    }

    private static QaMediaPort.PreparedMedia callMedia(
            Supplier<QaMediaPort.PreparedMedia> call) {
        try {
            QaMediaPort.PreparedMedia prepared = call.get();
            if (prepared == null) {
                throw new RagException(RagException.MEDIA_UNAVAILABLE,
                        "Media preparation returned no result");
            }
            return prepared;
        } catch (RagException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new RagException(RagException.MEDIA_UNAVAILABLE, "Media preparation is unavailable",
                    failure);
        }
    }

    private static MediaResult acceptMedia(QaMediaPort.PreparedMedia prepared,
            QaMediaPort.MediaBudget budget, MediaResult base) {
        List<QaMediaPort.InlineMedia> images = new ArrayList<>(base.images());
        List<QaMediaPort.TextSegment> segments = new ArrayList<>(base.textSegments());
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>(base.missing());
        for (QaMediaPort.MissingMedia item : prepared.missing()) {
            if (item != null) {
                missing.add(item);
            }
        }
        int count = images.size();
        long bytes = 0;
        for (QaMediaPort.InlineMedia existing : images) {
            bytes += existing.content().length;
        }
        for (QaMediaPort.InlineMedia image : prepared.images()) {
            if (image == null) {
                continue;
            }
            long size = image.content().length;
            if (size > budget.maxItemBytes()) {
                missing.add(new QaMediaPort.MissingMedia(image.attachmentId(), null, image.imageId(),
                        "MEDIA_ITEM_TOO_LARGE"));
                continue;
            }
            if (count >= budget.maxItems() || bytes + size > budget.maxTotalBytes()) {
                missing.add(new QaMediaPort.MissingMedia(image.attachmentId(), null, image.imageId(),
                        "MEDIA_BUDGET_EXCEEDED"));
                continue;
            }
            images.add(image);
            count++;
            bytes += size;
        }
        for (QaMediaPort.TextSegment segment : prepared.textSegments()) {
            if (segment != null) {
                segments.add(segment);
            }
        }
        return new MediaResult(List.copyOf(images), List.copyOf(segments), List.copyOf(missing));
    }

    private static EvidenceSearchPort.Scope scopeFor(QaPorts.OriginSnapshot origin) {
        if (origin == null || origin.type() == null) {
            throw new RagException(RagException.INVALID_PATH, "The frozen path has no origin");
        }
        return switch (origin.type()) {
            case DIRECT -> EvidenceSearchPort.Scope.all();
            case COURSE -> {
                if (origin.courseId() == null) {
                    throw new RagException(RagException.INVALID_PATH,
                            "A course origin requires its course ID");
                }
                yield new EvidenceSearchPort.Scope(origin.courseId(), null, null);
            }
            case SECTION -> {
                if (origin.courseId() == null || origin.sectionId() == null) {
                    throw new RagException(RagException.INVALID_PATH,
                            "A section origin requires its course and section IDs");
                }
                yield new EvidenceSearchPort.Scope(origin.courseId(), origin.sectionId(), null);
            }
            case MATERIAL -> {
                if (origin.materialVersionId() == null) {
                    throw new RagException(RagException.INVALID_PATH,
                            "A material origin requires its material version ID");
                }
                if (origin.courseId() != null && origin.sectionId() == null) {
                    yield new EvidenceSearchPort.Scope(origin.courseId(), null, null);
                }
                yield new EvidenceSearchPort.Scope(origin.courseId(), origin.sectionId(),
                        origin.materialVersionId());
            }
        };
    }

    private static SplitPath splitPath(QaPorts.FrozenPath path) {
        if (path == null || path.ownerId() == null) {
            throw new RagException(RagException.INVALID_PATH, "A frozen path with an owner is required");
        }
        List<QaPorts.FrozenMessage> ordered = path.orderedMessages();
        if (ordered == null || ordered.isEmpty()) {
            throw new RagException(RagException.INVALID_PATH, "The frozen path has no messages");
        }
        int currentIndex = -1;
        for (int index = ordered.size() - 1; index >= 0; index--) {
            QaPorts.FrozenMessage message = ordered.get(index);
            if (message != null && "USER".equalsIgnoreCase(message.role())) {
                currentIndex = index;
                break;
            }
        }
        if (currentIndex < 0) {
            throw new RagException(RagException.INVALID_PATH,
                    "The frozen path does not end with a user question");
        }
        for (int index = currentIndex + 1; index < ordered.size(); index++) {
            if (ordered.get(index) != null) {
                throw new RagException(RagException.INVALID_PATH,
                        "The frozen path must end with the current user question");
            }
        }
        return new SplitPath(ordered.get(currentIndex), history(ordered.subList(0, currentIndex)));
    }

    private static List<QaPorts.FrozenMessage> history(List<QaPorts.FrozenMessage> preceding) {
        List<QaPorts.FrozenMessage> history = new ArrayList<>();
        for (QaPorts.FrozenMessage message : preceding) {
            if (message == null) {
                continue;
            }
            String role = message.role() == null ? "" : message.role().toLowerCase(Locale.ROOT);
            if (!"user".equals(role) && !"assistant".equals(role)) {
                throw new RagException(RagException.INVALID_PATH,
                        "The frozen path contains an unsupported message role");
            }
            history.add(message);
        }
        return List.copyOf(history);
    }

    private record SplitPath(QaPorts.FrozenMessage current, List<QaPorts.FrozenMessage> history) { }

    private record AttachmentCollection(List<ContextBuilder.AttachmentInput> valid,
            List<ContextBuilder.AttachmentInput> budgetOrder,
            List<QaMediaPort.MissingMedia> missing, Map<UUID, String> filenames,
            Map<UUID, Integer> owners) { }

    private record MediaResult(List<QaMediaPort.InlineMedia> images,
            List<QaMediaPort.TextSegment> textSegments,
            List<QaMediaPort.MissingMedia> missing) { }
}
