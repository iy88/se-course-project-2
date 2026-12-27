package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.async.QaStageResults.PersistedEmbedding;
import io.github.iy88.project2.qa.async.QaStageResults.PersistedPlan;
import io.github.iy88.project2.qa.async.QaStageResults.PersistedRerank;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaGenerationStreamPublisher;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationStageFingerprints;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.HistoryVector;
import io.github.iy88.project2.qa.rag.PathContextMeter;
import io.github.iy88.project2.qa.rag.RagEvidence;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalContext;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import io.github.iy88.project2.qa.stream.QaAnswerBasisReader;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** Runs one claimed model stage with current-round evidence revalidation before model outbound. */
final class QaStageExecution {
    private final QaStageGuard guard;
    private final QaStageResults results;
    private final EvidenceSearchPort search;
    private final RagPipeline ragPipeline;
    private final QaQueryEmbedding queryEmbedding;
    private final QaModelCallGateway modelGateway;
    private final StreamWriter streams;
    private final StreamBatchPolicy batchPolicy;
    private final QaGenerationBridgeSettings settings;
    private final Clock clock;
    private final GenerationStageResultCodec resultCodec = new GenerationStageResultCodec();
    private final QaPlanStage planStage;
    private final QaAnswerBasisReader basisReader;
    private final MaterialSourcePorts materials;

    QaStageExecution(QaStageGuard guard, QaStageResults results, EvidenceSearchPort search,
            RagPipeline ragPipeline, QaQueryEmbedding queryEmbedding, QaModelCallGateway modelGateway,
            StreamWriter streams, StreamBatchPolicy batchPolicy, QaGenerationBridgeSettings settings,
            Clock clock, QaAnswerBasisReader basisReader, MaterialSourcePorts materials) {
        this.guard = Objects.requireNonNull(guard);
        this.results = Objects.requireNonNull(results);
        this.search = Objects.requireNonNull(search);
        this.ragPipeline = Objects.requireNonNull(ragPipeline);
        this.queryEmbedding = Objects.requireNonNull(queryEmbedding);
        this.modelGateway = Objects.requireNonNull(modelGateway);
        this.streams = Objects.requireNonNull(streams);
        this.batchPolicy = Objects.requireNonNull(batchPolicy);
        this.settings = Objects.requireNonNull(settings);
        this.clock = Objects.requireNonNull(clock);
        this.basisReader = Objects.requireNonNull(basisReader);
        this.materials = Objects.requireNonNull(materials);
        this.planStage = new QaPlanStage(guard, results, modelGateway, settings, clock, resultCodec);
    }

    QaStageOutcome execute(QaStageClaim claim) {
        if (!settings.supportsOptions(claim.generationOptions())) {
            throw new GenerationWorkFailure("QA_GENERATION_CONFIGURATION_CHANGED", false);
        }
        Instant deadline = claim.executionDeadline().isBefore(claim.generationDeadline())
                ? claim.executionDeadline() : claim.generationDeadline();
        guard.checkDeadline(deadline);
        QaPorts.FrozenPath path = guard.readPath(claim);
        if (path.ownerId() == null || !path.ownerId().equals(claim.actorId())) {
            throw new GenerationWorkFailure("QA_PATH_INVALID", false);
        }
        QaPorts.DependencySet dependencySet = QaStageSupport.dependencies(claim, path);
        // A direct embedding does only local string work before its send guard. Rewritten
        // queries still need an entry check before loading the plan and resolving the target.
        if (claim.stage() != GenerationStage.QUERY_EMBEDDING || path.effectiveQueryRewriteEnabled()) {
            guard.refreshAndValidate(claim, dependencySet, null);
            guard.checkDeadline(deadline);
        }
        GenerationWorkContext context = context(claim, deadline);
        return switch (claim.stage()) {
            case PLAN -> planStage.execute(claim, path, context, deadline, dependencySet);
            case QUERY_EMBEDDING -> embed(claim, path, deadline, dependencySet);
            case RERANK -> rerank(claim, path, context, deadline, dependencySet);
            case GENERATE -> generate(claim, path, context, deadline);
            default -> throw new GenerationWorkFailure(QaModelStageWorker.STALE_GENERATION, false);
        };
    }

    private QaStageOutcome embed(QaStageClaim claim, QaPorts.FrozenPath path, Instant deadline,
            QaPorts.DependencySet dependencySet) {
        String question = RagPipeline.currentQuestion(path);
        if (!path.effectiveQueryRewriteEnabled()) {
            return embedWithoutRewrite(claim, question, deadline, dependencySet);
        }
        String planFingerprint = QaStageSupport.planFingerprint(claim, path, settings);
        PersistedPlan plan = results.loadPlan(claim, planFingerprint);
        List<String> queries = retrievalQueries(question, plan.plan());
        RetrievalTarget target = QaRetrievalHistory.embeddingTarget(search, queryEmbedding);
        List<RagPipeline.QueryVector> vectors = embedQueries(claim, queries, deadline, dependencySet);
        String fingerprint = GenerationStageFingerprints.embedding(question, claim.actorId(),
                claim.answerVersionId(), planFingerprint, queries,
                QaRetrievalHistory.targetProfile(target));
        String payload = resultCodec.encodeEmbedding(new GenerationStageResultCodec.QueryEmbedding(
                fingerprint, primaryVector(question, queries, vectors), vectors, planFingerprint, target));
        return QaStageOutcome.succeeded(fingerprint, fingerprint, payload);
    }

    private QaStageOutcome embedWithoutRewrite(QaStageClaim claim, String question,
            Instant deadline, QaPorts.DependencySet dependencySet) {
        String fingerprint = GenerationStageFingerprints.embedding(question, claim.actorId(),
                claim.answerVersionId());
        // Attachment-only questions have no outbound call but still require validation.
        if (question.isBlank()) {
            guard.refreshAndValidate(claim, dependencySet, null);
            guard.checkDeadline(deadline);
        }
        float[] vector = question.isBlank() ? new float[0] : embedOne(claim, question, deadline, dependencySet);
        QaStageSupport.validateVector(vector);
        String payload = resultCodec.encodeEmbedding(
                new GenerationStageResultCodec.QueryEmbedding(fingerprint, vector, List.of(), null, null));
        return QaStageOutcome.succeeded(fingerprint, fingerprint, payload);
    }

    private List<RagPipeline.QueryVector> embedQueries(QaStageClaim claim, List<String> queries,
            Instant deadline, QaPorts.DependencySet dependencySet) {
        List<RagPipeline.QueryVector> vectors = new ArrayList<>(queries.size());
        for (String query : queries) {
            float[] vector = embedOne(claim, query, deadline, dependencySet);
            if (vector == null || vector.length == 0) {
                throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false);
            }
            QaStageSupport.validateVector(vector);
            vectors.add(new RagPipeline.QueryVector(query, vector));
        }
        return List.copyOf(vectors);
    }

    private float[] embedOne(QaStageClaim claim, String query, Instant deadline, QaPorts.DependencySet dependencySet) {
        try {
            guard.checkDeadline(deadline);
            guard.refreshAndValidate(claim, dependencySet, null);
            guard.checkDeadline(deadline);
            return queryEmbedding.embed(query, claim.actorId(), claim.answerVersionId());
        } catch (GenerationWorkFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false, failure);
        }
    }

    private QaStageOutcome rerank(QaStageClaim claim, QaPorts.FrozenPath path,
            GenerationWorkContext context, Instant deadline, QaPorts.DependencySet dependencySet) {
        String question = RagPipeline.currentQuestion(path);
        PersistedEmbedding embedding = results.loadEmbedding(claim);
        boolean rewrite = path.effectiveQueryRewriteEnabled();
        PersistedPlan plan = rewrite ? loadPlan(claim, path) : null;
        verifyEmbedding(claim, path, question, embedding, plan, rewrite);
        RetrievalContext retrieval = retrievalContext(claim, path, question, plan, deadline, true);
        List<RagPipeline.QueryVector> vectors = embeddingVectors(question, embedding, plan, rewrite);
        RagPipeline.RetrievalCandidates retrieved =
                ragPipeline.retrieveCandidates(path, request(claim), vectors, retrieval);
        var evidence = RagPipeline.rerankRevalidation(path, retrieved.candidates(), retrieved.sections());
        var candidates = RagPipeline.candidatesForRerank(retrieved.candidates(), retrieved.sections());
        String rerankQuery = rerankQuery(question, plan);
        String fingerprint = GenerationStageFingerprints.rerank(rerankQuery, embedding.fingerprint(),
                candidates);
        List<GenerationStageResultCodec.Score> scores = new ArrayList<>();
        if (!candidates.isEmpty()) {
            guard.checkDeadline(deadline);
            // The local rerank gateway records no input documents. Admit the complete
            // candidate set once per actual send, after the quota / provider wait.
            for (RagPipeline.RerankScore score : modelGateway.rerank(context, rerankQuery, candidates,
                    deadline, () -> {
                        guard.refreshAndValidate(claim, dependencySet, evidence);
                        guard.checkDeadline(deadline);
                    })) {
                scores.add(new GenerationStageResultCodec.Score(score.evidenceId(), score.score()));
            }
        }
        List<CandidateRef> candidateRefs = retrieved.candidates().stream()
                .map(CandidateRef::from)
                .toList();
        String payload = resultCodec.encodeRerank(new GenerationStageResultCodec.Rerank(fingerprint,
                embedding.fingerprint(), candidateRefs, scores, retrieved.sources(),
                plan == null ? null : plan.fingerprint(), !rerankQuery.equals(question),
                retrieved.sections().stream().map(EvidenceSearchPort.SectionPassage::ref).toList()));
        return QaStageOutcome.succeeded(fingerprint, fingerprint, payload);
    }

    private QaStageOutcome generate(QaStageClaim claim, QaPorts.FrozenPath path,
            GenerationWorkContext context, Instant deadline) {
        String question = RagPipeline.currentQuestion(path);
        PersistedEmbedding embedding = results.loadEmbedding(claim);
        PersistedRerank rerank = results.loadRerank(claim);
        boolean rewrite = path.effectiveQueryRewriteEnabled();
        PersistedPlan plan = rewrite ? loadPlan(claim, path) : null;
        verifyEmbedding(claim, path, question, embedding, plan, rewrite);
        if (!embedding.fingerprint().equals(rerank.embeddingFingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        if (rewrite && !Objects.equals(rerank.planFingerprint(), plan.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        RagPipeline.Request request = request(claim);
        List<CandidateRef> references = rerank.candidates();
        List<EvidenceSearchPort.Evidence> restored = ragPipeline.restoreCandidates(references);
        var sections = rerank.sections().isEmpty() ? List.<EvidenceSearchPort.SectionPassage>of()
                : ragPipeline.restoreSections(path, rerank.sections());
        if (!matchesCandidateReferences(references, restored)
                || !GenerationStageFingerprints.rerank(
                        rerank.contextualQuery() ? rerankQuery(question, plan) : question, embedding.fingerprint(),
                        RagPipeline.candidatesForRerank(restored, sections)).equals(rerank.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        RetrievalContext selection = new RetrievalContext(settings.retrievalOptions(),
                plan == null ? null : plan.plan(), List.of(), null);
        RagPipeline.Outcome outcome = ragPipeline.prepareFromCandidates(path, request, restored,
                (query, candidates) -> rerank.scores().stream()
                        .map(score -> new RagPipeline.RerankScore(score.evidenceId(), score.score()))
                        .toList(), evidence -> { }, selection, rerank.sources(), sections);
        guard.checkDeadline(deadline);
        if (outcome.contextUsage() == null || outcome.contextUsage().usedInputTokens() == null) {
            throw new GenerationWorkFailure(RagException.CONTEXT_COUNT_UNAVAILABLE, false);
        }
        QaGenerationStreamPublisher publisher = new QaGenerationStreamPublisher(streams,
                claim.generationId(), claim.sessionId(), claim.answerVersionId(), claim.streamAttemptId(),
                claim.streamProducerExecutionEpoch(), claim.committedBatchNo(), deadline, batchPolicy,
                clock, List.of());
        QaPorts.DependencySet generateDependencies = QaStageSupport.dependencies(claim, path);
        EvidenceSearchPort.Revalidation revalidation =
                ragPipeline.generationRevalidation(path, outcome.evidence());
        var sent = new EvidenceSearchPort.Revalidation(revalidation.scope(), revalidation.evidence(), outcome.sections());
        guard.refreshAndValidate(claim, generateDependencies, sent);
        guard.checkDeadline(deadline);
        AtomicBoolean contentDeltaSeen = new AtomicBoolean();
        AtomicBoolean thinkingDeltaSeen = new AtomicBoolean();
        boolean publishSources = claim.committedBatchNo() == 0;
        Map<CitationSource, String> fileNames = publishSources ? citationFileNames(outcome.evidence()) : Map.of();
        if (publishSources) {
            UUID previous = QaGenerationStreamPublisher.previousCompleteAnswerVersion(path);
            if (previous != null) {
                publisher.notePreviousBasis(basisReader.readAnswerBasis(previous));
            }
        }
        modelGateway.generate(context, outcome.messages(), outcome.contextUsage().usedInputTokens(),
                deadline, () -> {
                    guard.checkDeadline(deadline);
                    guard.refreshAndValidate(claim, generateDependencies, sent);
                    guard.checkDeadline(deadline);
                }, delta -> {
                    // Keep the send guard free of stream writes. Sources still precede either channel.
                    publisher.publishSources(outcome.evidence(), fileNames, outcome.sections());
                    if (delta.kind().isContent()) {
                        contentDeltaSeen.set(true);
                    } else if (delta.kind().isThinking()) {
                        thinkingDeltaSeen.set(true);
                    }
                    publisher.accept(delta);
                }, reply -> {
                    publisher.publishSources(outcome.evidence(), fileNames, outcome.sections());
                    publishFinalAggregate(publisher, reply, contentDeltaSeen.get(),
                            thinkingDeltaSeen.get());
                    publisher.flush();
                    return publisher.committedBatchNo();
                }, claim.taskId(), claim.itemId());
        String fingerprint = GenerationStageFingerprints.generate(claim.generationId(),
                claim.stageRevision(), claim.executionEpoch(), publisher.committedBatchNo());
        return QaStageOutcome.succeeded(fingerprint, fingerprint, null);
    }

    private Map<CitationSource, String> citationFileNames(List<RagEvidence> evidence) {
        if (evidence.isEmpty()) {
            return Map.of();
        }
        Set<CitationSource> sources = evidence.stream()
                .map(item -> new CitationSource(item.materialId(), item.materialVersionId(), item.materialFileId()))
                .collect(Collectors.toUnmodifiableSet());
        Map<CitationSource, String> names;
        try {
            names = Map.copyOf(materials.citationFileNames(sources));
        } catch (RuntimeException unavailable) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true, unavailable);
        }
        if (sources.stream().anyMatch(source -> names.getOrDefault(source, "").isBlank())) {
            throw new GenerationWorkFailure("QA_DEPENDENCY_UNAVAILABLE", true);
        }
        return names;
    }

    /** Publishes aggregate reply channels only when streaming did not already deliver them. */
    static void publishFinalAggregate(QaGenerationStreamPublisher publisher,
            GenerationProvider.GenerationResult reply, boolean contentDeltaSeen,
            boolean thinkingDeltaSeen) {
        Objects.requireNonNull(publisher, "publisher");
        Objects.requireNonNull(reply, "reply");
        if (reply.thinking() != null && !thinkingDeltaSeen) {
            publisher.accept(GenerationProvider.GenerationDelta.thinking(reply.thinking()));
        }
        if (!reply.text().isEmpty() && !contentDeltaSeen) {
            publisher.accept(GenerationProvider.GenerationDelta.content(reply.text()));
        }
    }

    private static String rerankQuery(String question, PersistedPlan plan) {
        if (plan == null || plan.plan().fallback()) {
            return question;
        }
        String resolved = plan.plan().queryTexts().stream()
                .filter(query -> !query.equals(question.strip()))
                .collect(java.util.stream.Collectors.joining("\n"));
        if (resolved.isEmpty()) {
            return question;
        }
        return resolved.substring(0, resolved.offsetByCodePoints(0,
                Math.min(2000, resolved.codePointCount(0, resolved.length()))));
    }

    private PersistedPlan loadPlan(QaStageClaim claim, QaPorts.FrozenPath path) {
        return results.loadPlan(claim, QaStageSupport.planFingerprint(claim, path, settings));
    }

    private void verifyEmbedding(QaStageClaim claim, QaPorts.FrozenPath path, String question,
            PersistedEmbedding embedding, PersistedPlan plan, boolean rewrite) {
        if (!rewrite) {
            String expected = GenerationStageFingerprints.embedding(question, claim.actorId(),
                    claim.answerVersionId());
            if (!expected.equals(embedding.fingerprint())) {
                throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
            }
            return;
        }
        List<String> queries = retrievalQueries(question, plan.plan());
        RetrievalTarget target = QaRetrievalHistory.resolveTarget(search, queryEmbedding);
        String expected = GenerationStageFingerprints.embedding(question, claim.actorId(),
                claim.answerVersionId(), plan.fingerprint(), queries,
                QaRetrievalHistory.targetProfile(target));
        if (!expected.equals(embedding.fingerprint())
                || !Objects.equals(embedding.planFingerprint(), plan.fingerprint())
                || !Objects.equals(embedding.target(), target)) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        for (String query : queries) {
            if (embedding.queries().stream().noneMatch(item -> item.query().equals(query))) {
                throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
            }
        }
    }

    private List<RagPipeline.QueryVector> embeddingVectors(String question,
            PersistedEmbedding embedding, PersistedPlan plan, boolean rewrite) {
        if (!rewrite) {
            if (question.isBlank()) {
                return List.of();
            }
            return List.of(new RagPipeline.QueryVector(question, embedding.vector()));
        }
        List<String> queries = retrievalQueries(question, plan.plan());
        List<RagPipeline.QueryVector> vectors = new ArrayList<>(queries.size());
        for (String query : queries) {
            RagPipeline.QueryVector found = embedding.queries().stream()
                    .filter(item -> item.query().equals(query)).findFirst()
                    .orElseThrow(() -> new GenerationWorkFailure(
                            QaModelStageWorker.FINGERPRINT_MISMATCH, false));
            vectors.add(found);
        }
        return List.copyOf(vectors);
    }

    private RetrievalContext retrievalContext(QaStageClaim claim, QaPorts.FrozenPath path,
            String question, PersistedPlan plan, Instant deadline, boolean useHistory) {
        var options = settings.retrievalOptions();
        RetrievalTarget target = QaRetrievalHistory.resolveTarget(search, queryEmbedding);
        List<HistoryVector> history = useHistory && options.historyEnhancementActive() && target != null
                ? QaRetrievalHistory.historyVectors(claim, path, question, target, queryEmbedding,
                        deadline, guard)
                : List.of();
        return new RetrievalContext(options, plan == null ? null : plan.plan(), history, target);
    }

    private static List<String> retrievalQueries(String question, io.github.iy88.project2.qa.rag.RetrievalPlan plan) {
        List<String> queries = new ArrayList<>();
        if (question != null && !question.isBlank()) {
            queries.add(question);
        }
        for (String query : plan.queryTexts()) {
            if (!queries.contains(query)) {
                queries.add(query);
            }
        }
        return List.copyOf(queries);
    }

    private static float[] primaryVector(String question, List<String> queries,
            List<RagPipeline.QueryVector> vectors) {
        if (queries.isEmpty()) {
            return new float[0];
        }
        for (RagPipeline.QueryVector item : vectors) {
            if (item.query().equals(question)) {
                return item.vector();
            }
        }
        return vectors.getFirst().vector();
    }

    private RagPipeline.Request request(QaStageClaim claim) {
        return new RagPipeline.Request(claim.sessionId(), PathContextMeter.SYSTEM_PROMPT,
                settings.limitsFor(claim.generationOptions()), settings.budget());
    }

    private static boolean matchesCandidateReferences(List<CandidateRef> refs,
            List<EvidenceSearchPort.Evidence> restored) {
        if (refs.size() != restored.size()) {
            return false;
        }
        for (int index = 0; index < refs.size(); index++) {
            EvidenceSearchPort.Evidence evidence = restored.get(index);
            if (evidence == null || !refs.get(index).equals(CandidateRef.from(evidence))) {
                return false;
            }
        }
        return true;
    }

    private static GenerationWorkContext context(QaStageClaim claim, Instant deadline) {
        return new GenerationWorkContext(claim.generationId(), claim.sessionId(), claim.actorId(),
                claim.accessLevel(), claim.questionVersionId(), claim.answerVersionId(), claim.requestId(),
                claim.orderedContext(), claim.stage(), claim.stageRevision(), claim.generationDispatchNo(),
                claim.executionEpoch(), claim.streamAttemptId(), claim.streamProducerExecutionEpoch(),
                claim.committedBatchNo(), claim.acceptedAt(), claim.generationDeadline(), deadline,
                claim.generationOptions());
    }
}
