package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.ElasticsearchRest;
import io.github.iy88.project2.search.SearchIndex;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import io.github.iy88.project2.search.embedding.StubEmbeddingBudget;
import io.github.iy88.project2.search.query.CourseSearchService;
import io.github.iy88.project2.search.query.SearchSnapshotStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

final class GenerationScenario {
    private final String prefix = "rag-chunks-g" + UUID.randomUUID() + "-";
    private final UUID course = UUID.randomUUID();
    private final UUID content = UUID.randomUUID();
    private final CoursePorts courses = mock(CoursePorts.class);
    private final SearchProjection projection;
    private final Map<String, SearchProjection.Manifest> manifests = new ConcurrentHashMap<>();
    private final Map<String, Integer> widths = new ConcurrentHashMap<>();
    private final JdbcTemplate jdbc;
    private final IndexGenerationStore generations;
    private final IndexExecutionStore attempts;
    private final RuntimeStateStore runtime;
    private final OutboxStore outbox;
    private final SemanticCourseCatalogPort catalog;
    private final SemanticSourcePort semanticSource;
    private final GenerationRolloverStore store;
    private final IndexExecutor executor;
    private final EmbeddingSettings old;
    private volatile boolean badVector;
    private boolean badManifest;
    private boolean emptyProbe;
    private volatile boolean holdOldQuery;
    private final CountDownLatch pinned = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);
    private volatile TextEmbeddingModel.Request last;

    GenerationScenario(ApplicationContext context) {
        this(context, null);
    }

    GenerationScenario(ApplicationContext context, SearchProjection real) {
        old = EmbeddingSettings.derive("first", real == null ? 3 : 1024, 30000, prefix);
        projection = real == null ? mock(SearchProjection.class) : real;
        jdbc = context.getBean(JdbcTemplate.class);
        generations = context.getBean(IndexGenerationStore.class);
        attempts = context.getBean(IndexExecutionStore.class);
        runtime = context.getBean(RuntimeStateStore.class);
        outbox = context.getBean(OutboxStore.class);
        catalog = context.getBean(SemanticCourseCatalogPort.class);
        semanticSource = context.getBean(SemanticSourcePort.class);
        store = context.getBean(GenerationRolloverStore.class);
        var initial = embedding(old);
        executor = new IndexExecutor(courses, mock(MaterialPorts.class), initial, generations,
                context.getBean(SnapshotStore.class), new ProjectionWriter(projection), attempts);
        if (real == null) {
            configureProjection();
        }
        var active = new CoursePorts.ActiveCourse(course, content, 1, Instant.now(), UUID.randomUUID(), List.of());
        when(courses.browse(any())).thenReturn(new CoursePorts.BrowsePage(
                List.of(new CoursePorts.BrowseCourse(active, "title", "intro", null)), null));
        when(courses.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(
                List.of(active), List.of(), List.of(), List.of()));
        when(courses.frozenForIndex(any())).thenReturn(new CoursePorts.FrozenCourse(
                new CoursePorts.ActiveCourseIdentity(course, content, 1), "title", "intro", 1, "hash", null, List.of()));
        attempts.register(new PublicationPort.Intent(new PublicationPort.Candidate(
                PublicationPort.Kind.COURSE, course, content, 1, "hash"), null, null, null));
        executor.execute(attempts.claimDue().orElseThrow());
        when(courses.frozenForIndex(any())).thenThrow(new AssertionError("Must use immutable PG snapshot"));
    }

    void realDimensionChange(ElasticsearchRest rest) throws Exception {
        var empty = emptyMaterial();
        var next = EmbeddingSettings.derive("first", 768, 30000, prefix);
        var worker = worker(next);
        search(next, old);
        badVector = true;
        assertThatThrownBy(worker::runDue).isInstanceOf(EmbeddingUnavailable.class);
        search(next, old);
        badVector = false;
        holdOldQuery = true;
        var service = searchService(embedding(next));
        var inFlight = CompletableFuture.supplyAsync(() -> service.publicSearch(null, null, "title", 1, 10));
        try {
            assertThat(pinned.await(5, TimeUnit.SECONDS)).isTrue();
            worker.runDue();
            search(next, next);
        } finally {
            resume.countDown();
        }
        assertThat(inFlight.get(10, TimeUnit.SECONDS).items()).singleElement()
                .satisfies(item -> assertThat(item.courseId()).isEqualTo(course));
        var cleanup = new ElasticsearchGenerationCleanup(jdbc.getDataSource(), rest, prefix);
        assertThat(cleanup.clearRetired()).isZero();
        jdbc.update("UPDATE search_embedding_generation SET cleanup_after = now() WHERE generation_status = 'RETIRED'");
        cleanup.runDue();
        assertThat(projection.exists(old.indexName())).isFalse();
        assertThat(projection.exists(next.indexName())).isTrue();
        var verification = attempts.lockCurrentReceipt(empty.key()).orElseThrow().verification();
        assertThat(verification.vectorDimensions()).isEqualTo(768);
        assertThat(projection.verify(next.indexName(), verification.indexScope()).documentCount()).isZero();
        search(next, next);
        var before = last;
        rest.send(new co.elastic.clients.transport.rest5_client.low_level.Request("DELETE", "/" + next.indexName()));
        assertThat(projection.exists(next.indexName())).isFalse();
        worker.runDue();
        assertThat(last).isSameAs(before);
        var active = generations.active().orElseThrow();
        assertThat(active.generation()).isNotIn(next.generation(), old.generation());
        assertThat(projection.verify(active.indexName(), verification.indexScope()).documentCount()).isZero();
        search(next, new EmbeddingSettings(next.provider(), next.model(), next.dimensions(), next.callTimeoutMillis(),
                prefix, active.generation(), active.indexName()));
    }

    private CourseSearchService searchService(EmbeddingService embedding) {
        // Generation scenarios assert every attempt, so this double never reuses a snapshot.
        SearchSnapshotStore snapshots = new SearchSnapshotStore() {
            @Override
            public Optional<Snapshot> findAndRefresh(String fingerprint, long revision, String generation) {
                return Optional.empty();
            }

            @Override
            public SearchSnapshotStore.Snapshot publish(String fingerprint,
                    SearchSnapshotStore.Snapshot candidate) {
                return candidate;
            }
        };
        return new CourseSearchService(courses, mock(MaterialPorts.class), embedding, projection, attempts, generations, snapshots,
                attempts::indexRevision);
    }

    private IndexAttempt emptyMaterial() {
        attempts.register(new PublicationPort.Intent(new PublicationPort.Candidate(
                PublicationPort.Kind.MATERIAL, UUID.randomUUID(), UUID.randomUUID(), 1, "empty"), null, 1L, "files"));
        var claim = attempts.claimDue().orElseThrow();
        var attempt = claim.attempt();
        String scope = IndexDocumentBuilder.scope(attempt, old.generation());
        var manifest = new ProjectionWriter(projection).write(attempt, old.generation(), old.indexName(),
                old.dimensions(), scope, List.of(), List.of());
        assertThat(attempts.markVerified(claim, new PublicationPort.Verification(old.generation(),
                old.dimensions(), scope, 0, 0, manifest.chunkDigest()), 0)).isTrue();
        return attempt;
    }

    void dimensionChange() throws Exception {
        var next = EmbeddingSettings.derive("first", 4, 2000, prefix);
        var worker = worker(next);
        badVector = true;
        assertThatThrownBy(worker::runDue).isInstanceOf(EmbeddingUnavailable.class);
        search(next, old);
        badVector = false;
        badManifest = true;
        assertThatThrownBy(worker::runDue).hasMessageContaining("verification mismatch");
        search(next, old);
        badManifest = false;
        emptyProbe = true;
        assertThatThrownBy(worker::runDue).hasMessageContaining("vector search returned no matching document");
        search(next, old);
        emptyProbe = false;
        try (var publishing = jdbc.getDataSource().getConnection()) {
            publishing.setAutoCommit(false);
            try (var statement = publishing.prepareStatement(
                    "SELECT attempt FROM search_index_attempt WHERE subject_id = ? FOR UPDATE")) {
                statement.setObject(1, course);
                statement.execute();
                worker.runDue();
                searchDuringPublication(next);
            } finally {
                publishing.rollback();
            }
        }
        jdbc.execute("ALTER TABLE search_active_scope ADD CONSTRAINT reject_switch CHECK (vector_dimensions = 3)");
        try {
            assertThatThrownBy(worker::runDue).hasMessageContaining("reject_switch");
            search(next, old);
        } finally {
            jdbc.execute("ALTER TABLE search_active_scope DROP CONSTRAINT reject_switch");
        }
        activateSemanticGeneration(worker);
        search(next, next);
        assertThat(jdbc.queryForObject("SELECT vector_dimensions FROM search_active_scope", Integer.class)).isEqualTo(4);
        var rest = mock(ElasticsearchRest.class);
        var cleanup = new ElasticsearchGenerationCleanup(jdbc.getDataSource(), rest, prefix);
        assertThat(cleanup.clearRetired()).isZero();
        jdbc.update("UPDATE search_embedding_generation SET cleanup_after = now() WHERE generation_status = 'RETIRED'");
        when(rest.find(any())).thenAnswer(call -> {
            co.elastic.clients.transport.rest5_client.low_level.Request request = call.getArgument(0);
            assertThat(request.getEndpoint()).isEqualTo("/" + old.indexName());
            return Optional.empty();
        });
        assertThat(cleanup.clearRetired()).isOne();
        search(next, next);
    }

    private void activateSemanticGeneration(GenerationRollover worker) {
        when(catalog.readCurrent(List.of(course))).thenReturn(List.of(new SemanticCourseCatalogPort.CourseEntry(
                course, content, 1, "title", "", null, null, null, List.of(), Instant.now(), List.of())));
        var oldRef = semanticSource.freezePublishedVectorManifest(course, old.generation()).orElseThrow();
        verifyNoInteractions(outbox);
        when(outbox.persist(any())).thenThrow(new IllegalStateException("Semantic outbox unavailable"))
                .thenReturn(UUID.randomUUID());

        assertThatThrownBy(worker::runDue).hasMessage("Semantic outbox unavailable");
        assertThat(semanticSource.currentGeneration()).isEqualTo(old.generation());
        assertThat(semanticSource.freezePublishedVectorManifest(course, old.generation())).contains(oldRef);

        worker.runDue();
        String generation = semanticSource.currentGeneration();
        assertThat(generation).isNotEqualTo(old.generation());
        var newRef = semanticSource.freezePublishedVectorManifest(course, generation).orElseThrow();
        assertThat(newRef.dimensions()).isEqualTo(4);
        assertThat(semanticSource.readFrozenVectorPage(newRef, null, 100).complete()).isTrue();
        assertThatThrownBy(() -> semanticSource.readFrozenVectorPage(oldRef, null, 100))
                .isInstanceOf(SemanticSourcePort.SourceManifestUnavailable.class);
        UUID epoch = runtime.current().orElseThrow().recoveryEpoch();
        verify(outbox, times(2)).persist(argThat(intent ->
                SemanticTopology.GENERATION_CHANGED.equals(intent.envelope().routingKey())
                        && epoch.equals(intent.envelope().recoveryEpoch())
                        && (generation + "\n" + epoch).equals(intent.envelope().payloadRef())));
    }

    private void searchDuringPublication(EmbeddingSettings next) {
        var service = searchService(embedding(next));
        assertThat(service.publicSearch(null, null, "title", 1, 10).items()).hasSize(1);
        assertThat(last.dimensions()).isEqualTo(old.dimensions());
        assertThat(generations.active().orElseThrow().generation()).isEqualTo(old.generation());
    }

    void ruleChange() {
        // A previous release verified this scope with other text rules and one document fewer.
        String executionDigest = store.inventory().getFirst().verificationDigest();
        jdbc.update("UPDATE search_index_attempt SET projection_rules = 'text0' WHERE subject_id = ?", course);
        var target = store.register(old);
        assertThat(target.generation()).isNotEqualTo(generations.active().orElseThrow().generation());
        var section = new CoursePorts.IndexSection(UUID.randomUUID(), "梯度", UUID.randomUUID(), "Fourier",
                "f(x) = (x+1)");
        // doReturn replaces a stub that throws; when(...) would call the throwing stub first.
        doReturn(new CoursePorts.FrozenCourse(new CoursePorts.ActiveCourseIdentity(course, content, 1), "title",
                "intro", 1, "hash", null, List.of(section))).when(courses).frozenForIndex(any());
        worker(old).runDue();
        var active = generations.active().orElseThrow();
        assertThat(active.generation()).isEqualTo(target.generation());
        var attempt = store.inventory().getFirst();
        var receipt = attempts.lockCurrentReceipt(attempt.key()).orElseThrow().verification();
        assertThat(receipt.modelGeneration()).isEqualTo(target.generation());
        assertThat(receipt.expectedDocumentCount()).isEqualTo(3);
        assertThat(receipt.verificationDigest()).isNotEqualTo(executionDigest);
        assertThat(manifests.get(target.indexName() + receipt.indexScope()).chunkDigest())
                .isEqualTo(receipt.verificationDigest());
        // The execution keeps the facts it was verified with; receipts describe the current projection.
        assertThat(jdbc.queryForObject("SELECT verification_digest FROM search_index_attempt WHERE subject_id = ?",
                String.class, course)).isEqualTo(executionDigest);
        assertThat(jdbc.queryForObject("SELECT projection_rules FROM search_index_attempt WHERE subject_id = ?",
                String.class, course)).isEqualTo(IndexDocumentBuilder.RULES_VERSION);
        assertThat(jdbc.queryForObject("SELECT projection_digest FROM search_index_attempt WHERE subject_id = ?",
                String.class, course)).isEqualTo(receipt.verificationDigest());
        // Unchanged rules do not roll again.
        assertThat(store.register(old).generation()).isEqualTo(target.generation());
        // Recovery of the rebuilt generation reads the immutable snapshot and needs no publication port.
        widths.remove(target.indexName());
        when(courses.frozenForIndex(any())).thenThrow(new AssertionError("Must use immutable PG snapshot"));
        worker(old).runDue();
        var restored = generations.active().orElseThrow();
        assertThat(restored.generation()).isNotEqualTo(target.generation());
        assertThat(attempts.lockCurrentReceipt(attempt.key()).orElseThrow().verification().verificationDigest())
                .isEqualTo(receipt.verificationDigest());
    }

    private GenerationRollover worker(EmbeddingSettings config) {
        return new GenerationRollover(jdbc, store, generations, executor, projection, embedding(config),
                runtime);
    }

    private void search(EmbeddingSettings configured, EmbeddingSettings expected) {
        var service = searchService(embedding(configured));
        assertThat(service.publicSearch(null, null, "title", 1, 10).items())
                .singleElement().satisfies(item -> assertThat(item.courseId()).isEqualTo(course));
        float[] vector = new float[expected.dimensions()];
        vector[0] = 1;
        var attempt = store.inventory().getFirst();
        var receipt = attempts.lockCurrentReceipt(attempt.key()).orElseThrow().verification();
        assertThat(receipt.modelGeneration()).isEqualTo(expected.generation());
        assertThat(receipt.vectorDimensions()).isEqualTo(expected.dimensions());
        var scope = receipt.indexScope();
        var query = new SearchProjection.Query(java.util.Set.of("COURSE_METADATA"), List.of(scope),
                expected.generation(), "title", vector, 1, 10);
        assertThat(projection.knn(expected.indexName(), query)).hasSize(1);
        assertThat(last.model()).isEqualTo(expected.model());
        assertThat(last.dimensions()).isEqualTo(expected.dimensions());
        assertThat(generations.active().orElseThrow().indexName()).isEqualTo(expected.indexName());
    }

    private EmbeddingService embedding(EmbeddingSettings config) {
        var admission = mock(EmbeddingAdmissionPort.class);
        when(admission.verify(any())).thenReturn(true);
        when(admission.acquire(any(), anyLong())).thenAnswer(invocation -> {
            Instant now = Instant.now();
            return new EmbeddingAdmissionPort.Allocated(invocation.getArgument(0), now,
                    now.plusSeconds(5), now.plusSeconds(15));
        });
        var calls = mock(ModelCallRepository.class);
        doCallRealMethod().when(calls).prepareAuthorized(any(), any(), any());
        return new EmbeddingService(request -> {
            last = request;
            if (holdOldQuery && request.textType() == TextEmbeddingModel.TextType.QUERY
                    && request.dimensions() == old.dimensions()) {
                pinned.countDown();
                try {
                    assertThat(resume.await(25, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
            float[] vector = new float[badVector && request.dimensions() != old.dimensions() ? old.dimensions() : request.dimensions()];
            vector[0] = 1;
            return new TextEmbeddingModel.Result("req", 1L, 1L, java.util.stream.IntStream
                    .range(0, request.texts().size()).mapToObj(index -> new TextEmbeddingModel.Item(index, vector))
                    .toList());
        }, admission, calls, config, Clock.systemUTC(), StubEmbeddingBudget.INSTANCE);
    }

    private void configureProjection() {
        when(projection.exists(any())).thenAnswer(call -> widths.containsKey(call.getArgument(0, String.class)));
        doAnswer(call -> {
            String index = call.getArgument(0);
            List<SearchIndex.Document> docs = call.getArgument(1);
            for (var doc : docs) {
                var fields = doc.fields();
                if ("manifest".equals(fields.get("document_kind"))) {
                    int count = (Integer) fields.get("chunk_count");
                    manifests.put(index + fields.get("scope_key"), new SearchProjection.Manifest(
                            count, fields.get("chunk_digest").toString(), count));
                } else {
                    widths.put(index, ((float[]) fields.get("embedding")).length);
                }
            }
            return null;
        }).when(projection).write(any(), any());
        when(projection.verify(any(), any())).thenAnswer(call -> badManifest
                ? new SearchProjection.Manifest(0, "invalid", 0)
                : manifests.get(call.getArgument(0, String.class) + call.getArgument(1, String.class)));
        when(projection.knn(any(), any())).thenAnswer(call -> {
            String index = call.getArgument(0);
            SearchProjection.Query query = call.getArgument(1);
            assertThat(index).isEqualTo(prefix + query.modelGeneration());
            assertThat(widths.get(index)).isEqualTo(query.vector().length);
            assertThat(manifests).containsKey(index + query.scopes().getFirst());
            if (emptyProbe && !index.equals(old.indexName())) {
                return List.of();
            }
            if (!query.documentKinds().contains("COURSE_METADATA")) {
                return List.of();
            }
            return List.of(new SearchProjection.Hit("id", "metadata", "COURSE_METADATA", course.toString(),
                    content.toString(), null, null, null, "title", "intro", "", "COURSE", "metadata", 1.0));
        });
    }
}
