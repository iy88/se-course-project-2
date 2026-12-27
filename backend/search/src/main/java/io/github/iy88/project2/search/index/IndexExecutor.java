package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.WorkLease;
import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;

/** Executes one accepted index attempt and writes a receipt only after exact-scope verification. */
public final class IndexExecutor {
    private static final int BATCH = 18;
    private final CoursePorts courses;
    private final MaterialPorts materials;
    private final EmbeddingService embeddings;
    private final IndexGenerationStore generations;
    private final SnapshotStore snapshots;
    private final ProjectionWriter writer;
    private final IndexExecutionStore store;
    private final IndexDocumentBuilder documents = new IndexDocumentBuilder();

    public IndexExecutor(CoursePorts courses, MaterialPorts materials, EmbeddingService embeddings,
            IndexGenerationStore generations,
            SnapshotStore snapshots, ProjectionWriter writer, IndexExecutionStore store) {
        this.courses = Objects.requireNonNull(courses, "courses");
        this.materials = Objects.requireNonNull(materials, "materials");
        this.embeddings = Objects.requireNonNull(embeddings, "embeddings");
        this.generations = generations;
        this.snapshots = snapshots;
        this.writer = writer;
        this.store = store;
    }

    public void execute(IndexExecutionStore.Claim claim) {
        try (WorkLease lease = WorkLease.start(WorkLease.interval(IndexExecutionStore.STALE_RUNNING_AFTER),
                IndexExecutionStore.STALE_RUNNING_AFTER, () -> store.renewAttempt(claim))) {
            execute(claim, lease);
        }
    }

    private void execute(IndexExecutionStore.Claim claim, WorkLease lease) {
        IndexAttempt attempt = claim.attempt();
        String projectionScope = null;
        try {
            progress(lease);
            EmbeddingService embedding = embeddings;
            IndexGeneration generation = generations.ensure(embedding.settings());
            progress(lease);
            embedding = embedding.forActiveGeneration(generation);
            var settings = embedding.settings();
            if (generations.hasVerifiedScopes()) {
                progress(lease);
                writer.requireExisting(settings.indexName());
            }
            progress(lease);
            List<IndexDocument> source = frozenDocuments(attempt);
            progress(lease);
            if (!store.isCurrentRecovery(claim.recoveryEpoch())) {
                return;
            }
            String scope = IndexDocumentBuilder.scope(attempt, settings.generation());
            var vectors = vectors(attempt, embedding, source, () -> progress(lease), save -> {
                if (!store.saveBatch(claim, save)) {
                    throw new LeaseLost();
                }
            });
            progress(lease);
            if (!store.beginProjection(claim, scope)) {
                return;
            }
            projectionScope = scope;
            var manifest = writer.write(attempt, settings.generation(), settings.indexName(), settings.dimensions(),
                    scope, source, vectors, () -> progress(lease));
            progress(lease);
            PublicationPort.Verification verification = new PublicationPort.Verification(
                    settings.generation(), settings.dimensions(), scope, source.size(),
                    manifest.documentCount(), manifest.chunkDigest());
            if (!store.markVerified(claim, verification, manifest.documentCount())) {
                store.cleanUpLateProjection(claim, scope);
            }
        } catch (LeaseLost lost) {
            cleanUpLateProjection(claim, projectionScope);
        } catch (IndexDocumentBuilder.InputChanged changed) {
            if (leaseActive(lease)) {
                store.markSuperseded(claim, "INDEX_INPUT_CHANGED");
            }
        } catch (EmbeddingUnavailable unavailable) {
            fail(claim, lease, unavailable.code());
            cleanUpLateProjection(claim, projectionScope);
        } catch (SearchFailure failure) {
            fail(claim, lease, "INDEX_DEPENDENCY_UNAVAILABLE");
            cleanUpLateProjection(claim, projectionScope);
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(IndexExecutor.class).warn("Index attempt failed ({})",
                    failure.getClass().getSimpleName());
            fail(claim, lease, "INDEX_EXECUTION_FAILED");
            cleanUpLateProjection(claim, projectionScope);
        }
    }

    private static void progress(WorkLease lease) {
        try {
            lease.progress();
        } catch (IllegalStateException expired) {
            throw new LeaseLost();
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
        var source = projectionDocuments(attempt);
        var settings = target.settings();
        var vectors = vectors(attempt, target, source, () -> { }, Runnable::run);
        var manifest = writer.write(attempt, settings.generation(), settings.indexName(), settings.dimensions(),
                attempt.indexScope(), source, vectors);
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

    private List<float[]> vectors(IndexAttempt attempt, EmbeddingService embedding, List<IndexDocument> source,
            Runnable progress, Consumer<Runnable> persistBatch) {
        var settings = embedding.settings();
        var inputs = inputs(source);
        return snapshots.find(attempt, settings.generation(), attempt.inputDigest(), inputs)
                .or(() -> snapshots.previousCourse(attempt, settings, inputs).map(reused -> {
                    // Only the numbers are reusable. New documents and receipts carry this candidate's IDs.
                    progress.run();
                    persistBatch.accept(() -> snapshots.save(attempt, settings.generation(), settings.model(),
                            settings.dimensions(), inputs, reused));
                    return reused;
                }))
                .orElseGet(() -> embed(attempt, embedding, inputs, progress, persistBatch));
    }

    private List<IndexDocument> frozenDocuments(IndexAttempt attempt) {
        if (attempt.kind() == PublicationPort.Kind.COURSE) {
            CoursePorts.FrozenCourse frozen = courses.frozenForIndex(attempt.key());
            if (frozen == null) {
                throw new IndexDocumentBuilder.InputChanged();
            }
            return documents.course(attempt, frozen);
        }
        MaterialPorts.FrozenMaterial frozen = materials.frozenForIndex(attempt.key());
        if (frozen == null) {
            throw new IndexDocumentBuilder.InputChanged();
        }
        return documents.material(attempt, frozen);
    }

    private List<float[]> embed(IndexAttempt attempt, EmbeddingService embedding,
            List<SnapshotStore.SnapshotInput> inputs, Runnable progress, Consumer<Runnable> persistBatch) {
        List<float[]> vectors = new ArrayList<>(inputs.size());
        ModelUsagePort.Purpose purpose = attempt.kind() == PublicationPort.Kind.COURSE
                ? ModelUsagePort.Purpose.COURSE_INDEX : ModelUsagePort.Purpose.MATERIAL_INDEX;
        String generation = embedding.settings().generation();
        for (int start = 0; start < inputs.size(); start += BATCH) {
            progress.run();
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
            progress.run();
            persistBatch.accept(() -> snapshots.save(attempt, generation, embedding.settings().model(),
                    embedding.settings().dimensions(), batch, result.vectors()));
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

    private static boolean leaseActive(WorkLease lease) {
        try {
            lease.check();
            return true;
        } catch (IllegalStateException expired) {
            return false;
        }
    }

    private void fail(IndexExecutionStore.Claim claim, WorkLease lease, String code) {
        if (!leaseActive(lease)) {
            return;
        }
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

    private void cleanUpLateProjection(IndexExecutionStore.Claim claim, String scope) {
        if (scope != null) {
            store.cleanUpLateProjection(claim, scope);
        }
    }

    private static final class LeaseLost extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
    }
}
