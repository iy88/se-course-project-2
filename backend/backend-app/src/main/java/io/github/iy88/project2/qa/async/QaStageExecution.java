package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.async.QaStageResults.PersistedEmbedding;
import io.github.iy88.project2.qa.async.QaStageResults.PersistedRerank;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaGenerationStreamPublisher;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationStageFingerprints;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.PathContextMeter;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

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

    QaStageExecution(QaStageGuard guard, QaStageResults results, EvidenceSearchPort search,
            RagPipeline ragPipeline, QaQueryEmbedding queryEmbedding, QaModelCallGateway modelGateway,
            StreamWriter streams, StreamBatchPolicy batchPolicy, QaGenerationBridgeSettings settings,
            Clock clock) {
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
    }

    QaStageOutcome execute(QaStageClaim claim) {
        Instant deadline = claim.executionDeadline().isBefore(claim.generationDeadline())
                ? claim.executionDeadline() : claim.generationDeadline();
        guard.checkDeadline(deadline);
        QaPorts.FrozenPath path = guard.readPath(claim);
        if (path.ownerId() == null || !path.ownerId().equals(claim.actorId())) {
            throw new GenerationWorkFailure("QA_PATH_INVALID", false);
        }
        QaPorts.DependencySet dependencySet = dependencies(claim, path);
        QaPorts.ProbeStamp stamp = guard.probe(dependencySet);
        guard.lockAndValidate(claim, dependencySet, stamp);
        guard.checkDeadline(deadline);
        GenerationWorkContext context = context(claim, deadline);
        return switch (claim.stage()) {
            case QUERY_EMBEDDING -> embed(claim, path, deadline);
            case RERANK -> rerank(claim, path, context, deadline, dependencySet, stamp);
            case GENERATE -> generate(claim, path, context, deadline);
            default -> throw new GenerationWorkFailure(QaModelStageWorker.STALE_GENERATION, false);
        };
    }

    private QaStageOutcome embed(QaStageClaim claim, QaPorts.FrozenPath path, Instant deadline) {
        String question = RagPipeline.currentQuestion(path);
        String fingerprint = GenerationStageFingerprints.embedding(question, claim.actorId(),
                claim.answerVersionId());
        float[] vector;
        if (question.isBlank()) {
            vector = new float[0];
        } else {
            try {
                guard.checkDeadline(deadline);
                vector = queryEmbedding.embed(question, claim.actorId(), claim.answerVersionId());
            } catch (GenerationWorkFailure failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false, failure);
            }
        }
        QaStageSupport.validateVector(vector);
        String payload = resultCodec.encodeEmbedding(
                new GenerationStageResultCodec.QueryEmbedding(fingerprint, vector));
        return QaStageOutcome.succeeded(fingerprint, fingerprint, payload);
    }

    private QaStageOutcome rerank(QaStageClaim claim, QaPorts.FrozenPath path,
            GenerationWorkContext context, Instant deadline, QaPorts.DependencySet dependencySet,
            QaPorts.ProbeStamp stamp) {
        String question = RagPipeline.currentQuestion(path);
        PersistedEmbedding embedding = results.loadEmbedding(claim);
        String expectedEmbedding = GenerationStageFingerprints.embedding(question, claim.actorId(),
                claim.answerVersionId());
        if (!expectedEmbedding.equals(embedding.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        var evidence = RagPipeline.retrieveForRerank(search, path, request(claim), embedding.vector());
        var candidates = RagPipeline.candidatesForRerank(evidence.evidence());
        String fingerprint = GenerationStageFingerprints.rerank(question, embedding.fingerprint(),
                candidates);
        List<GenerationStageResultCodec.Score> scores = new ArrayList<>();
        if (!candidates.isEmpty()) {
            guard.checkDeadline(deadline);
            guard.lockAndValidate(claim, dependencySet, stamp, evidence);
            guard.checkDeadline(deadline);
            for (RagPipeline.RerankScore score : modelGateway.rerank(context, question, candidates,
                    deadline, () -> {
                        guard.lockAndValidate(claim, dependencySet, stamp, evidence);
                        guard.checkDeadline(deadline);
                    })) {
                scores.add(new GenerationStageResultCodec.Score(score.evidenceId(), score.score()));
            }
        }
        List<CandidateRef> candidateRefs = evidence.evidence().stream()
                .map(CandidateRef::from)
                .toList();
        String payload = resultCodec.encodeRerank(new GenerationStageResultCodec.Rerank(fingerprint,
                embedding.fingerprint(), candidateRefs, scores));
        return QaStageOutcome.succeeded(fingerprint, fingerprint, payload);
    }

    private QaStageOutcome generate(QaStageClaim claim, QaPorts.FrozenPath path,
            GenerationWorkContext context, Instant deadline) {
        String question = RagPipeline.currentQuestion(path);
        PersistedEmbedding embedding = results.loadEmbedding(claim);
        PersistedRerank rerank = results.loadRerank(claim);
        String expectedEmbedding = GenerationStageFingerprints.embedding(question, claim.actorId(),
                claim.answerVersionId());
        if (!expectedEmbedding.equals(embedding.fingerprint())
                || !embedding.fingerprint().equals(rerank.embeddingFingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        RagPipeline.Request request = request(claim);
        List<CandidateRef> references = rerank.candidates();
        List<EvidenceSearchPort.Evidence> restored = ragPipeline.restoreCandidates(references);
        if (!matchesCandidateReferences(references, restored)
                || !GenerationStageFingerprints.rerank(question, embedding.fingerprint(),
                        RagPipeline.candidatesForRerank(restored)).equals(rerank.fingerprint())) {
            throw new GenerationWorkFailure(QaModelStageWorker.FINGERPRINT_MISMATCH, false);
        }
        RagPipeline.Outcome outcome = ragPipeline.prepareFromCandidates(path, request, restored,
                (query, candidates) -> rerank.scores().stream()
                        .map(score -> new RagPipeline.RerankScore(score.evidenceId(), score.score()))
                        .toList());
        guard.checkDeadline(deadline);
        if (outcome.contextUsage() == null || outcome.contextUsage().usedInputTokens() == null) {
            throw new GenerationWorkFailure(RagException.CONTEXT_COUNT_UNAVAILABLE, false);
        }
        QaGenerationStreamPublisher publisher = new QaGenerationStreamPublisher(streams,
                claim.generationId(), claim.sessionId(), claim.answerVersionId(), claim.streamAttemptId(),
                claim.streamProducerExecutionEpoch(), claim.committedBatchNo(), deadline, batchPolicy,
                clock);
        publisher.noteEvidenceBasis(!outcome.evidence().isEmpty());
        QaPorts.DependencySet generateDependencies = dependencies(claim, path);
        EvidenceSearchPort.Revalidation revalidation =
                ragPipeline.generationRevalidation(path, outcome.evidence());
        guard.lockAndValidate(claim, generateDependencies, guard.probe(generateDependencies),
                revalidation);
        guard.checkDeadline(deadline);
        AtomicBoolean textDeltaSeen = new AtomicBoolean();
        boolean publishSources = claim.committedBatchNo() == 0;
        modelGateway.generate(context, outcome.messages(), outcome.contextUsage().usedInputTokens(),
                deadline, () -> {
                    guard.checkDeadline(deadline);
                    guard.lockAndValidate(claim, generateDependencies, guard.probe(generateDependencies),
                            revalidation);
                    guard.checkDeadline(deadline);
                    if (publishSources) {
                        publisher.publishSources(outcome.evidence());
                    }
                }, delta -> {
                    if (delta.kind() == GenerationProvider.DeltaKind.TEXT) {
                        textDeltaSeen.set(true);
                    }
                    publisher.accept(delta);
                }, reply -> {
                    if (!reply.text().isEmpty() && !textDeltaSeen.get()) {
                        publisher.accept(new GenerationProvider.GenerationDelta(
                                GenerationProvider.DeltaKind.TEXT, reply.text()));
                    }
                    publisher.flush();
                    return publisher.committedBatchNo();
                }, claim.taskId());
        String fingerprint = GenerationStageFingerprints.generate(claim.generationId(),
                claim.stageRevision(), claim.executionEpoch(), publisher.committedBatchNo());
        return QaStageOutcome.succeeded(fingerprint, fingerprint, null);
    }

    private RagPipeline.Request request(QaStageClaim claim) {
        return new RagPipeline.Request(claim.sessionId(), PathContextMeter.SYSTEM_PROMPT, settings.limits(),
                settings.budget());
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

    private static QaPorts.DependencySet dependencies(QaStageClaim claim, QaPorts.FrozenPath path) {
        Set<UUID> attachmentIds = path.attachmentIds() == null ? Set.of() : path.attachmentIds();
        return new QaPorts.DependencySet(claim.actorId(), claim.sessionId(), claim.orderedContext(),
                attachmentIds);
    }

    private static GenerationWorkContext context(QaStageClaim claim, Instant deadline) {
        return new GenerationWorkContext(claim.generationId(), claim.sessionId(), claim.actorId(),
                claim.accessLevel(), claim.questionVersionId(), claim.answerVersionId(), claim.requestId(),
                claim.orderedContext(), claim.stage(), claim.stageRevision(), claim.generationDispatchNo(),
                claim.executionEpoch(), claim.streamAttemptId(), claim.streamProducerExecutionEpoch(),
                claim.committedBatchNo(), claim.acceptedAt(), claim.generationDeadline(), deadline);
    }
}
