package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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

    public RagPipeline(EvidenceSearchPort evidenceSearch, QaMediaPort mediaPort,
            TokenCounter tokenCounter) {
        this.evidenceSearch = Objects.requireNonNull(evidenceSearch, "evidenceSearch");
        this.mediaPort = Objects.requireNonNull(mediaPort, "mediaPort");
        this.tokenCounter = Objects.requireNonNull(tokenCounter, "tokenCounter");
        this.meter = new ContextMeter(tokenCounter);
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

    public record Outcome(List<RagMessage> messages, List<RagEvidence> evidence,
            List<QaMediaPort.InlineMedia> images, List<QaMediaPort.MissingMedia> missingMedia,
            QaViews.ContextUsage contextUsage, boolean generalKnowledgeOnly) {
        public Outcome {
            messages = List.copyOf(messages);
            evidence = List.copyOf(evidence);
            images = List.copyOf(images);
            missingMedia = List.copyOf(missingMedia);
            if (contextUsage == null) {
                throw new IllegalArgumentException("A context usage projection is required");
            }
        }
    }

    public Outcome prepare(QaPorts.FrozenPath path, Request request, QueryEmbedder queryEmbedder,
            Reranker reranker) {
        return prepare(path, request, queryEmbedder, reranker, evidence -> { });
    }

    public Outcome prepare(QaPorts.FrozenPath path, Request request, QueryEmbedder queryEmbedder,
            Reranker reranker, EvidenceGate rerankGate) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(queryEmbedder, "queryEmbedder");
        Objects.requireNonNull(reranker, "reranker");
        Objects.requireNonNull(rerankGate, "rerankGate");
        SplitPath split = splitPath(path);
        EvidenceSearchPort.Scope scope = scopeFor(path.origin());
        String question = split.current().text() == null ? "" : split.current().text();
        List<String> queries = !request.retrievalQueries().isEmpty()
                ? request.retrievalQueries()
                : question.isBlank() ? List.of() : List.of(question);
        List<EvidenceSearchPort.Evidence> found = retrieve(evidenceSearch, queries, scope,
                request, queryEmbedder);
        List<EvidenceSearchPort.Evidence> ranked = found.isEmpty()
                ? List.of() : rerank(question.isBlank() ? queries.getFirst() : question, found,
                        reranker, scope, rerankGate);
        return complete(path, request, split, question, ranked);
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
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(reranker, "reranker");
        Objects.requireNonNull(rerankGate, "rerankGate");
        SplitPath split = splitPath(path);
        EvidenceSearchPort.Scope scope = scopeFor(path.origin());
        String question = split.current().text() == null ? "" : split.current().text();
        List<EvidenceSearchPort.Evidence> restored = List.copyOf(candidates);
        String rerankQuestion = question;
        if (rerankQuestion.isBlank() && !request.retrievalQueries().isEmpty()) {
            rerankQuestion = request.retrievalQueries().getFirst();
        }
        List<EvidenceSearchPort.Evidence> ranked = restored.isEmpty()
                ? List.of() : rerank(rerankQuestion, restored, reranker, scope, rerankGate);
        return complete(path, request, split, question, ranked);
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
            String question, List<EvidenceSearchPort.Evidence> ranked) {
        List<RagEvidence> selected = selectEvidence(ranked, request.budget());
        MediaResult media = prepareMedia(path, request, split.current(), selected);
        List<RagEvidence> sentEvidence = withSentMediaRefs(selected, media.images());
        String currentText = currentUserText(question, sentEvidence, media);
        List<RagMessage.ImagePart> imageParts = media.images().stream()
                .map(image -> new RagMessage.ImagePart(image.imageId(), image.attachmentId(),
                        image.materialId(), image.materialVersionId(), image.materialFileId(),
                        image.mediaType(), image.locator(), image.content()))
                .toList();
        List<RagMessage> messages = new ArrayList<>();
        messages.add(RagMessage.system(request.systemPrompt()));
        for (QaPorts.FrozenMessage message : split.history()) {
            String role = message.role().toLowerCase(Locale.ROOT);
            messages.add(new RagMessage(role, List.of(new RagMessage.TextPart(
                    message.text() == null ? "" : message.text()))));
        }
        messages.add(RagMessage.user(currentText, imageParts));
        QaViews.ContextUsage usage = meter.enforce(messages, request.limits());
        return new Outcome(List.copyOf(messages), sentEvidence, media.images(), media.missing(), usage,
                sentEvidence.isEmpty());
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

    private static List<EvidenceSearchPort.Evidence> retrieve(EvidenceSearchPort evidenceSearch,
            List<String> queries,
            EvidenceSearchPort.Scope scope, Request request, QueryEmbedder embedder) {
        if (queries.isEmpty()) {
            return List.of();
        }
        int searchLimit = Math.min(100, Math.max(20, request.budget().maxEvidence() * 5));
        Map<String, EvidenceSearchPort.Evidence> byId = new LinkedHashMap<>();
        Map<String, Double> scores = new HashMap<>();
        for (String query : queries) {
            float[] vector;
            try {
                vector = embedder.embed(query);
            } catch (RuntimeException failure) {
                throw new RagException(RagException.QUERY_VECTOR_INVALID,
                        "Query embedding is unavailable", failure);
            }
            validateVector(vector);
            List<EvidenceSearchPort.Evidence> results;
            try {
                results = evidenceSearch.search(new EvidenceSearchPort.Query(query, vector, scope,
                        searchLimit));
            } catch (EvidenceSearchPort.Unavailable failure) {
                throw new RagException(RagException.SEARCH_UNAVAILABLE,
                        failure.getMessage() == null ? "Evidence search is unavailable" : failure.getMessage(),
                        failure);
            } catch (RuntimeException failure) {
                throw new RagException(RagException.SEARCH_UNAVAILABLE,
                        "Evidence search is unavailable", failure);
            }
            if (results == null) {
                throw new RagException(RagException.SEARCH_UNAVAILABLE,
                        "Evidence search returned no result");
            }
            Set<String> seen = new HashSet<>();
            int rank = 0;
            for (EvidenceSearchPort.Evidence evidence : results) {
                if (evidence == null) {
                    throw new RagException(RagException.SEARCH_UNAVAILABLE,
                            "Evidence search returned an empty candidate");
                }
                if (!seen.add(evidence.evidenceId())) {
                    continue;
                }
                rank++;
                byId.putIfAbsent(evidence.evidenceId(), evidence);
                scores.merge(evidence.evidenceId(), 1.0 / (60 + rank), Double::sum);
            }
        }
        return scores.entrySet().stream()
                .sorted(Comparator.comparingDouble((Map.Entry<String, Double> entry) ->
                        entry.getValue()).reversed().thenComparing(Map.Entry::getKey))
                .map(entry -> byId.get(entry.getKey()))
                .toList();
    }

    private static List<EvidenceSearchPort.Evidence> rerank(String question,
            List<EvidenceSearchPort.Evidence> candidates, Reranker reranker,
            EvidenceSearchPort.Scope scope, EvidenceGate gate) {
        List<RerankCandidate> request = candidatesForRerank(candidates);
        gate.beforeRerank(revalidationForRerank(scope, candidates));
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
        Map<String, EvidenceSearchPort.Evidence> byId = new LinkedHashMap<>();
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
        return valid.entrySet().stream()
                .sorted(Comparator.comparingDouble((Map.Entry<String, Double> entry) ->
                        entry.getValue()).reversed().thenComparing(Map.Entry::getKey))
                .map(entry -> byId.get(entry.getKey()))
                .toList();
    }

    public static String currentQuestion(QaPorts.FrozenPath path) {
        String text = splitPath(path).current().text();
        return text == null ? "" : text;
    }

    public static List<RerankCandidate> candidatesForRerank(List<EvidenceSearchPort.Evidence> candidates) {
        return candidates.stream()
                .map(evidence -> new RerankCandidate(evidence.evidenceId(), evidence.title(),
                        evidence.text()))
                .toList();
    }

    public static EvidenceSearchPort.Revalidation retrieveForRerank(EvidenceSearchPort search,
            QaPorts.FrozenPath path, Request request, float[] vector) {
        String question = currentQuestion(path);
        var scope = scopeFor(path.origin());
        var found = retrieve(search, question.isBlank() ? List.of() : List.of(question), scope,
                request, ignored -> vector);
        return revalidationForRerank(scope, found);
    }

    private static EvidenceSearchPort.Revalidation revalidationForRerank(
            EvidenceSearchPort.Scope scope, List<EvidenceSearchPort.Evidence> candidates) {
        List<EvidenceSearchPort.Evidence> sent = new ArrayList<>(candidates.size());
        for (EvidenceSearchPort.Evidence evidence : candidates) {
            sent.add(new EvidenceSearchPort.Evidence(evidence.evidenceId(), evidence.materialId(),
                    evidence.materialVersionId(), evidence.materialFileId(), evidence.chunkKey(),
                    evidence.scopeKey(), evidence.modelGeneration(), evidence.publicationEpoch(),
                    evidence.sourceRevision(), evidence.locator(), evidence.text(), List.of(),
                    evidence.rank(), evidence.title()));
        }
        return new EvidenceSearchPort.Revalidation(scope, sent);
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

    private List<RagEvidence> selectEvidence(List<EvidenceSearchPort.Evidence> ranked, Budget budget) {
        List<RagEvidence> selected = new ArrayList<>();
        long usedTextTokens = 0;
        for (EvidenceSearchPort.Evidence evidence : ranked) {
            if (selected.size() >= budget.maxEvidence()) {
                break;
            }
            long cost = textTokens(evidence.text());
            if (usedTextTokens + cost > budget.maxEvidenceTextTokens()) {
                continue;
            }
            usedTextTokens += cost;
            selected.add(toEvidence(evidence, selected.size() + 1));
        }
        return List.copyOf(selected);
    }

    private RagEvidence toEvidence(EvidenceSearchPort.Evidence evidence, int rank) {
        EvidenceSearchPort.Locator locator = evidence.locator();
        return new RagEvidence(evidence.evidenceId(), evidence.materialId(), evidence.materialVersionId(),
                evidence.materialFileId(), evidence.chunkKey(), evidence.scopeKey(),
                evidence.modelGeneration(), evidence.publicationEpoch(), evidence.sourceRevision(),
                new QaPorts.Locator(locator.unitRef(), locator.start(), locator.end()), evidence.text(),
                evidence.mediaRefs(), rank, evidence.title());
    }

    private long textTokens(String text) {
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

    private MediaResult prepareMedia(QaPorts.FrozenPath path, Request request,
            QaPorts.FrozenMessage current, List<RagEvidence> selected) {
        Budget budget = request.budget();
        QaMediaPort.MediaBudget fullBudget = new QaMediaPort.MediaBudget(budget.maxMediaItems(),
                budget.maxMediaItemBytes(), budget.maxMediaTotalBytes());
        MediaResult result = MediaResult.EMPTY;
        if (!selected.isEmpty() && fullBudget.maxItems() > 0) {
            List<QaMediaPort.EvidenceLocator> locators = selected.stream()
                    .map(evidence -> new QaMediaPort.EvidenceLocator(evidence.evidenceId(),
                            evidence.materialId(), evidence.materialVersionId(), evidence.materialFileId(),
                            evidence.locator()))
                    .toList();
            QaMediaPort.PreparedMedia prepared = callMedia(() ->
                    mediaPort.readForEvidence(path.ownerId(), locators, fullBudget));
            result = acceptMedia(prepared, fullBudget, result);
        }
        List<QaPorts.AttachmentRef> attachments = current.attachments() == null ? List.of()
                : current.attachments().stream().filter(Objects::nonNull).toList();
        if (!attachments.isEmpty()) {
            int usedCount = result.images().size();
            long usedBytes = result.images().stream().mapToLong(image -> image.content().length).sum();
            int remainingItems = budget.maxMediaItems() - usedCount;
            long remainingBytes = budget.maxMediaTotalBytes() - usedBytes;
            if (remainingItems <= 0 || remainingBytes <= 0) {
                result = withAttachmentBudgetMissing(result, attachments);
            } else {
                QaMediaPort.MediaBudget remaining = new QaMediaPort.MediaBudget(remainingItems,
                        budget.maxMediaItemBytes(), remainingBytes);
                QaMediaPort.PreparedMedia prepared = callMedia(() ->
                        mediaPort.readForGeneration(path.ownerId(), request.sessionId(), attachments,
                                remaining));
                result = acceptMedia(prepared, fullBudget, result);
            }
        }
        return result;
    }

    private static MediaResult withAttachmentBudgetMissing(MediaResult base,
            List<QaPorts.AttachmentRef> attachments) {
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>(base.missing());
        for (QaPorts.AttachmentRef attachment : attachments) {
            if (attachment.attachmentId() != null) {
                missing.add(new QaMediaPort.MissingMedia(attachment.attachmentId(), null, null,
                        "MEDIA_BUDGET_EXCEEDED"));
            }
        }
        return new MediaResult(base.images(), base.textSegments(), List.copyOf(missing));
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

    private static List<RagEvidence> withSentMediaRefs(List<RagEvidence> selected,
            List<QaMediaPort.InlineMedia> sentImages) {
        List<RagEvidence> result = new ArrayList<>();
        for (RagEvidence evidence : selected) {
            result.add(withSentMediaRefs(evidence, sentImages));
        }
        return List.copyOf(result);
    }

    private static RagEvidence withSentMediaRefs(RagEvidence evidence,
            List<QaMediaPort.InlineMedia> sentImages) {
        List<EvidenceSearchPort.MediaRef> refs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (EvidenceSearchPort.MediaRef ref : evidence.mediaRefs()) {
            if (isSentImage(ref, sentImages)) {
                addRef(refs, seen, ref);
            }
        }
        addSentImageRefs(evidence, sentImages, refs, seen);
        return new RagEvidence(evidence.evidenceId(), evidence.materialId(),
                evidence.materialVersionId(), evidence.materialFileId(), evidence.chunkKey(),
                evidence.scopeKey(), evidence.modelGeneration(), evidence.publicationEpoch(),
                evidence.sourceRevision(), evidence.locator(), evidence.text(), List.copyOf(refs),
                evidence.rank(), evidence.title());
    }

    private static boolean isSentImage(EvidenceSearchPort.MediaRef ref,
            List<QaMediaPort.InlineMedia> sentImages) {
        for (QaMediaPort.InlineMedia image : sentImages) {
            if (image.imageId().equals(ref.mediaId())
                    || Objects.equals(image.materialVersionId(), ref.materialVersionId())
                    && Objects.equals(image.materialFileId(), ref.materialFileId())
                    && locatorMatches(image.locator(), ref.locator())) {
                return true;
            }
        }
        return false;
    }

    private static void addSentImageRefs(RagEvidence evidence,
            List<QaMediaPort.InlineMedia> sentImages, List<EvidenceSearchPort.MediaRef> refs,
            Set<String> seen) {
        for (QaMediaPort.InlineMedia image : sentImages) {
            if (!matchesEvidenceLocator(image, evidence)) {
                continue;
            }
            EvidenceSearchPort.Locator locator = new EvidenceSearchPort.Locator(
                    evidence.locator().unitRef(), evidence.locator().start(), evidence.locator().end());
            addRef(refs, seen, new EvidenceSearchPort.MediaRef(
                    image.materialId() == null ? evidence.materialId() : image.materialId(),
                    image.materialVersionId(), image.materialFileId(), image.imageId(),
                    image.mediaType(), locator));
        }
    }

    private static boolean matchesEvidenceLocator(QaMediaPort.InlineMedia image, RagEvidence evidence) {
        if (!Objects.equals(image.materialVersionId(), evidence.materialVersionId())) {
            return false;
        }
        if (image.materialFileId() != null && evidence.materialFileId() != null
                && !Objects.equals(image.materialFileId(), evidence.materialFileId())) {
            return false;
        }
        return locatorMatches(image.locator(), new EvidenceSearchPort.Locator(
                evidence.locator().unitRef(), evidence.locator().start(), evidence.locator().end()));
    }

    private static boolean locatorMatches(String imageLocator, EvidenceSearchPort.Locator locator) {
        if (imageLocator == null || imageLocator.isBlank() || locator == null
                || locator.unitRef() == null || locator.unitRef().isBlank()) {
            return true;
        }
        return imageLocator.equals(locator.unitRef());
    }

    private static void addRef(List<EvidenceSearchPort.MediaRef> refs, Set<String> seen,
            EvidenceSearchPort.MediaRef ref) {
        if (seen.add(ref.mediaId().toString())) {
            refs.add(ref);
        }
    }

    private static String currentUserText(String question, List<RagEvidence> evidence,
            MediaResult media) {
        StringBuilder text = new StringBuilder(question == null ? "" : question);
        if (evidence.isEmpty()) {
            text.append("\n\n[Evidence status] No eligible course material evidence was found. ")
                    .append("Answer from general knowledge and clearly state that no course material ")
                    .append("evidence supports the answer.");
        } else {
            text.append("\n\n[Course material evidence]");
            for (int index = 0; index < evidence.size(); index++) {
                RagEvidence item = evidence.get(index);
                text.append("\n[").append(index + 1).append("]");
                if (!item.title().isBlank()) {
                    text.append(' ').append(item.title());
                }
                if (item.locator().unitRef() != null && !item.locator().unitRef().isBlank()) {
                    text.append(" (").append(item.locator().unitRef()).append(')');
                }
                text.append('\n').append(item.text());
            }
        }
        for (QaMediaPort.TextSegment segment : media.textSegments()) {
            text.append("\n\n[");
            if (segment.attachmentId() != null) {
                text.append("Attachment");
                if (segment.filename() != null && !segment.filename().isBlank()) {
                    text.append(": ").append(segment.filename());
                }
            } else {
                text.append("Prepared text");
            }
            text.append("]\n").append(segment.text());
        }
        if (!media.missing().isEmpty()) {
            List<String> reasons = media.missing().stream().map(QaMediaPort.MissingMedia::reason)
                    .distinct().sorted().toList();
            text.append("\n\n[Media notice] Some referenced media or attachments were excluded: ")
                    .append(String.join(", ", reasons)).append('.');
        }
        return text.toString();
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
        List<QaPorts.FrozenMessage> history = new ArrayList<>();
        for (int index = 0; index < currentIndex; index++) {
            QaPorts.FrozenMessage message = ordered.get(index);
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
        return new SplitPath(ordered.get(currentIndex), List.copyOf(history));
    }

    private record SplitPath(QaPorts.FrozenMessage current, List<QaPorts.FrozenMessage> history) { }

    private record MediaResult(List<QaMediaPort.InlineMedia> images,
            List<QaMediaPort.TextSegment> textSegments,
            List<QaMediaPort.MissingMedia> missing) {
        private static final MediaResult EMPTY = new MediaResult(List.of(), List.of(), List.of());
    }
}
