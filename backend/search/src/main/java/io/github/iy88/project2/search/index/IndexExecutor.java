package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

/** Executes one accepted index attempt and writes a receipt only after exact-scope verification. */
public final class IndexExecutor {
    private static final int BATCH = 18;
    private final ObjectProvider<CoursePorts> courses;
    private final ObjectProvider<MaterialPorts> materials;
    private final ObjectProvider<EmbeddingService> embeddings;
    private final IndexGenerationStore generations;
    private final SnapshotStore snapshots;
    private final ProjectionWriter writer;
    private final IndexExecutionStore store;
    private final IndexDocumentBuilder documents = new IndexDocumentBuilder();

    public IndexExecutor(ObjectProvider<CoursePorts> courses, ObjectProvider<MaterialPorts> materials,
            ObjectProvider<EmbeddingService> embeddings, IndexGenerationStore generations,
            SnapshotStore snapshots, ProjectionWriter writer, IndexExecutionStore store) {
        this.courses = courses;
        this.materials = materials;
        this.embeddings = embeddings;
        this.generations = generations;
        this.snapshots = snapshots;
        this.writer = writer;
        this.store = store;
    }

    public void execute(IndexExecutionStore.Claim claim) {
        IndexAttempt attempt = claim.attempt();
        String scope = null;
        try {
            EmbeddingService embedding = embeddings.getIfAvailable();
            if (embedding == null) {
                fail(claim, "INDEX_DEPENDENCY_UNAVAILABLE");
                return;
            }
            IndexGeneration generation = generations.ensure(embedding.settings());
            embedding = embedding.forActiveGeneration(generation);
            var settings = embedding.settings();
            if (generations.hasVerifiedScopes()) {
                writer.requireExisting(settings.indexName());
            }
            List<IndexDocument> projectionDocuments = frozenDocuments(attempt);
            scope = IndexDocumentBuilder.scope(attempt, settings.generation());
            // Model calls and projection writes start only while the claimed recovery epoch is current.
            // An execution that outlived it leaves the attempt running for the stale-claim recovery.
            if (!store.isCurrentRecovery(claim.recoveryEpoch())) {
                return;
            }
            var manifest = project(attempt, embedding, scope, projectionDocuments);
            PublicationPort.Verification verification = new PublicationPort.Verification(
                    settings.generation(), settings.dimensions(), scope, projectionDocuments.size(),
                    manifest.documentCount(), manifest.chunkDigest());
            if (!store.markVerified(claim, verification, manifest.documentCount())) {
                store.enqueueCleanup(attempt, scope);
            }
        } catch (IndexDocumentBuilder.InputChanged changed) {
            store.markSuperseded(claim, "INDEX_INPUT_CHANGED");
        } catch (EmbeddingUnavailable unavailable) {
            fail(claim, unavailable.code());
            enqueueCleanup(attempt, scope);
        } catch (SearchFailure failure) {
            fail(claim, "INDEX_DEPENDENCY_UNAVAILABLE");
            enqueueCleanup(attempt, scope);
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(IndexExecutor.class).warn("Index attempt failed ({})",
                    failure.getClass().getSimpleName());
            fail(claim, "INDEX_EXECUTION_FAILED");
            enqueueCleanup(attempt, scope);
        }
    }

    /** One verified attempt written into a target generation; the manifest belongs to the documents written. */
    public record Projected(IndexAttempt attempt, SearchProjection.Manifest manifest, float[] vector) { }

    /** Copies the snapshot vectors into the target generation without calling the model. */
    Projected restore(IndexAttempt attempt, EmbeddingService target) {
        var source = projectionDocuments(attempt);
        var inputs = inputs(source);
        var settings = target.settings();
        var vectors = snapshots.find(attempt, attempt.modelGeneration(), attempt.inputDigest(), inputs)
                .orElseThrow(() -> new IllegalStateException("Active vector snapshot is incomplete"));
        snapshots.save(attempt, settings.generation(), settings.model(), settings.dimensions(), inputs, vectors);
        var manifest = writer.write(attempt, settings.generation(), settings.indexName(), settings.dimensions(),
                attempt.indexScope(), source, vectors);
        return new Projected(attempt, manifest, vectors.isEmpty() ? new float[0] : vectors.getFirst());
    }

    Projected rebuild(IndexAttempt attempt, EmbeddingService target) {
        // The publication receipt remains stable across concrete indices.
        var manifest = project(attempt, target, attempt.indexScope(), projectionDocuments(attempt));
        return new Projected(attempt, manifest, new float[0]);
    }

    /**
     * Documents of the current projection while they follow the current text rules. A scope projected by
     * other rules is rebuilt from its frozen input, which is checked against the accepted intent first:
     * only the rules can then explain a different result, so the current rules must reproduce the rest.
     */
    private List<IndexDocument> projectionDocuments(IndexAttempt attempt) {
        if (!attempt.currentRules()) {
            return frozenDocuments(attempt);
        }
        List<IndexDocument> stored = snapshots.documents(attempt);
        if (stored.size() == attempt.expectedDocumentCount()
                && IndexDocumentBuilder.digest(stored).equals(attempt.verificationDigest())) {
            return stored;
        }
        List<IndexDocument> rebuilt = frozenDocuments(attempt);
        if (!IndexDocumentBuilder.digest(rebuilt).equals(attempt.verificationDigest())) {
            throw new IndexDocumentBuilder.InputChanged();
        }
        return rebuilt;
    }

    private SearchProjection.Manifest project(IndexAttempt attempt,
            EmbeddingService embedding, String scope, List<IndexDocument> source) {
        var settings = embedding.settings();
        var inputs = inputs(source);
        var vectors = snapshots.find(attempt, settings.generation(), attempt.inputDigest(), inputs)
                .orElseGet(() -> embed(attempt, embedding, inputs));
        return writer.write(attempt, settings.generation(), settings.indexName(),
                settings.dimensions(), scope, source, vectors);
    }

    private List<IndexDocument> frozenDocuments(IndexAttempt attempt) {
        if (attempt.kind() == PublicationPort.Kind.COURSE) {
            CoursePorts port = courses.getIfAvailable();
            if (port == null) {
                throw new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "course port unavailable");
            }
            CoursePorts.FrozenCourse frozen = port.frozenForIndex(attempt.key());
            if (frozen == null) {
                throw new IndexDocumentBuilder.InputChanged();
            }
            return documents.course(attempt, frozen);
        }
        MaterialPorts port = materials.getIfAvailable();
        if (port == null) {
            throw new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "material port unavailable");
        }
        MaterialPorts.FrozenMaterial frozen = port.frozenForIndex(attempt.key());
        if (frozen == null) {
            throw new IndexDocumentBuilder.InputChanged();
        }
        return documents.material(attempt, frozen);
    }

    private List<float[]> embed(IndexAttempt attempt, EmbeddingService embedding,
            List<SnapshotStore.SnapshotInput> inputs) {
        List<float[]> vectors = new ArrayList<>(inputs.size());
        ModelUsagePort.Purpose purpose = attempt.kind() == PublicationPort.Kind.COURSE
                ? ModelUsagePort.Purpose.COURSE_INDEX : ModelUsagePort.Purpose.MATERIAL_INDEX;
        String generation = embedding.settings().generation();
        for (int start = 0; start < inputs.size(); start += BATCH) {
            List<SnapshotStore.SnapshotInput> batch = inputs.subList(start, Math.min(inputs.size(), start + BATCH));
            // A batch that an earlier attempt of the same input saved is not sent again.
            Optional<List<float[]>> saved = snapshots.find(attempt, generation, attempt.inputDigest(), batch);
            if (saved.isPresent()) {
                vectors.addAll(saved.get());
                continue;
            }
            List<String> texts = batch.stream().map(SnapshotStore.SnapshotInput::text).toList();
            var result = embedding.embedBatch(UUID.randomUUID(), purpose, texts,
                    requestKey(attempt, embedding.settings(), batch));
            snapshots.save(attempt, generation, embedding.settings().model(), embedding.settings().dimensions(),
                    batch, result.vectors());
            vectors.addAll(result.vectors());
        }
        return List.copyOf(vectors);
    }

    /**
     * Identifies one batch of one candidate under one model, so that a resend is linked to the call that was
     * sent for the same content before.
     */
    static String requestKey(IndexAttempt attempt, EmbeddingSettings settings,
            List<SnapshotStore.SnapshotInput> batch) {
        String content = batch.stream()
                .map(input -> input.chunkKey() + "\u0000" + input.text()).collect(Collectors.joining("\n"));
        return IndexDocument.digest(String.join("|", attempt.kind().name(), attempt.subjectId().toString(),
                attempt.candidateId().toString(), Long.toString(attempt.publicationEpoch()), settings.model(),
                Integer.toString(settings.dimensions()), IndexDocument.digest(content)));
    }

    private static List<SnapshotStore.SnapshotInput> inputs(List<IndexDocument> documents) {
        List<SnapshotStore.SnapshotInput> inputs = new ArrayList<>(documents.size());
        for (IndexDocument document : documents) {
            inputs.add(new SnapshotStore.SnapshotInput(document.chunkKey(), document.embeddingText(),
                    document.title(), document.locator(), document));
        }
        return List.copyOf(inputs);
    }

    private void fail(IndexExecutionStore.Claim claim, String code) {
        if (claim.attempt().attempt() >= 4) {
            store.markExhausted(claim, code);
            return;
        }
        Duration delay = switch ((int) claim.attempt().attempt()) {
            case 1 -> Duration.ofSeconds(5);
            case 2 -> Duration.ofSeconds(30);
            default -> Duration.ofSeconds(120);
        };
        store.markRetryable(claim, code, delay);
    }

    private void enqueueCleanup(IndexAttempt attempt, String scope) {
        if (scope != null && !scope.isBlank()) {
            store.enqueueCleanup(attempt, scope);
        }
    }
}
