package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelResults;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.search.ElasticsearchProjection;
import io.github.iy88.project2.search.SearchIndex;
import io.github.iy88.project2.search.evidence.EvidenceSnapshotStore;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.search.query.EvidenceSearchService;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

public class QaModelStageElasticsearchIT {
    private static final UUID COURSE = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final UUID CONTENT = UUID.fromString("30000000-0000-4000-8000-000000000002");
    private static final UUID SECTION = UUID.fromString("30000000-0000-4000-8000-000000000003");
    private static final UUID MATERIAL = UUID.fromString("30000000-0000-4000-8000-000000000004");
    private static final UUID VERSION = UUID.fromString("30000000-0000-4000-8000-000000000005");
    private static final UUID FILE = UUID.fromString("30000000-0000-4000-8000-000000000006");
    private static final String GENERATION = "gen-qa-es-it";
    private static final String SCOPE = "scope-qa-es-it";
    private static final long PUBLICATION_EPOCH = 2L;
    private static final long SOURCE_REVISION = 3L;
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());

    @Test
    void realPostgresAndElasticsearchDistinguishQaOriginsAndSharedBindings()
            throws IOException, ClassNotFoundException {
        String url = System.getenv("SK07_ES_TEST_URL");
        assumeTrue(url != null, "Requires the isolated Elasticsearch shard");
        URI origin = URI.create(url);
        assertThat(origin.getHost()).isIn("127.0.0.1", "[::1]");
        String username = required("SK07_ES_TEST_USERNAME");
        String password = required("SK07_ES_TEST_PASSWORD");
        String index = "project2-qa-matrix-it-" + UUID.randomUUID();
        try (var projection = new ElasticsearchProjection(origin, username, password, 5000)) {
            projection.ensureIndex(index, 2);
            try {
                QaScopeMatrix.run(index, projection);
            } finally {
                removeIndex(origin, username, password, index);
            }
        }
    }

    @Test
    void realElasticsearchRecallRunsOnceAndGenerationRestoresPersistedCandidates()
            throws Exception {
        String url = System.getenv("SK07_ES_TEST_URL");
        assumeTrue(url != null, "Set SK07_ES_TEST_URL to enable the isolated Elasticsearch QA stage probe");
        URI origin = URI.create(url);
        assertThat(origin.getHost()).isIn("127.0.0.1", "[::1]");
        String username = required("SK07_ES_TEST_USERNAME");
        String password = required("SK07_ES_TEST_PASSWORD");
        String index = "project2-qa-stage-it-" + UUID.randomUUID();

        try (ElasticsearchProjection projection =
                new ElasticsearchProjection(origin, username, password, 5000)) {
            try {
                projection.ensureIndex(index, 2);
                projection.write(index, List.of(
                        materialChunk("doc-1", "chunk-1", "Original explanation title",
                                "Explain X original evidence one.", new float[] {0.5f, 0.25f}),
                        materialChunk("doc-2", "chunk-2", "Original second title",
                                "Explain X original evidence two.", new float[] {0.25f, 0.5f})));
                projection.refresh(index);

                EvidenceSearchService realSearch = searchService(index, projection);
                CountingSearch counted = new CountingSearch(realSearch);
                QaModelStageWorkerTest fixture = new QaModelStageWorkerTest();
                fixture.setUp();
                QaModelStageWorker worker = fixture.workerWithSearch(counted);

                QaGenerationModelStageEntity embeddingStage = fixture.initialStage();
                worker.processModel(embeddingStage.route(), modelTask(embeddingStage));
                assertThat(embeddingStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
                worker.processCompleted(completedReceipt(fixture.generation(), embeddingStage));

                QaGenerationModelStageEntity rerankStage = activeStage(fixture);
                worker.processModel(rerankStage.route(), modelTask(rerankStage));
                assertThat(rerankStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
                assertThat(counted.searchCalls()).isEqualTo(1);
                worker.processCompleted(completedReceipt(fixture.generation(), rerankStage));

                projection.write(index, List.of(materialChunk("doc-1", "chunk-replacement",
                        "Changed ES title", "Explain X replacement course evidence.",
                        new float[] {0.5f, 0.25f})));
                projection.refresh(index);

                QaGenerationModelStageEntity generateStage = activeStage(fixture);
                worker.processModel(generateStage.route(), modelTask(generateStage));
                assertThat(generateStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
                assertThat(counted.searchCalls()).isEqualTo(1);
                assertThat(counted.restoreCalls()).isGreaterThanOrEqualTo(1);

                ArgumentCaptor<StreamEvents.Sources> sources =
                        ArgumentCaptor.forClass(StreamEvents.Sources.class);
                verify(fixture.streams()).sources(any(), sources.capture());
                assertThat(sources.getValue().sourceSummaries())
                        .extracting(QaViews.CitationView::titleSnapshot)
                        .containsExactlyInAnyOrder("Original explanation title",
                                "Original second title");
                assertThat(sources.getValue().sourceSummaries())
                        .flatExtracting(QaViews.CitationView::locators)
                        .extracting(QaViews.LocatorView::unitRef)
                        .containsExactlyInAnyOrder("p=1", "p=2");

                worker.processCompleted(completedReceipt(fixture.generation(), generateStage));
                assertThat(fixture.generation().state()).isEqualTo(GenerationState.COMPLETED);
            } finally {
                removeIndex(origin, username, password, index);
            }
        }
    }

    private static EvidenceSearchService searchService(String index, ElasticsearchProjection projection) {
        CoursePorts courses = mock(CoursePorts.class);
        MaterialPorts materials = mock(MaterialPorts.class,
                withSettings().extraInterfaces(MaterialPorts.CourseActivation.class));
        MaterialPorts.CourseActivation activations = (MaterialPorts.CourseActivation) materials;
        GenerationReader generations = mock(GenerationReader.class);
        EvidenceSnapshotStore snapshots = mock(EvidenceSnapshotStore.class);
        CoursePorts.ActiveCourse activeCourse = new CoursePorts.ActiveCourse(COURSE, CONTENT, 1L,
                Instant.parse("2026-12-01T00:00:00Z"), null, List.of());
        MaterialPorts.ActiveMaterial activeMaterial = new MaterialPorts.ActiveMaterial(MATERIAL,
                VERSION, SOURCE_REVISION, PUBLICATION_EPOCH, "fingerprint", "Material title");
        IndexExecutionStore.ActiveScope activeScope = new IndexExecutionStore.ActiveScope(
                VERSION, PUBLICATION_EPOCH, 1L, GENERATION, 2, SCOPE);
        when(courses.browse(any(CoursePorts.BrowseFilter.class))).thenReturn(
                new CoursePorts.BrowsePage(
                        List.of(new CoursePorts.BrowseCourse(activeCourse, "Course", "Intro", null)),
                        null));
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(
                new CoursePorts.ActiveProjection(List.of(activeCourse),
                        List.of(new CoursePorts.Binding(UUID.randomUUID(),
                                new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL)),
                        List.of(), List.of()));
        when(materials.activeProjection(List.of(MATERIAL))).thenReturn(List.of(activeMaterial));
        when(activations.lockAndValidate(any())).thenReturn(Optional.of(List.of(
                new MaterialPorts.ActivationEvidence(
                        new MaterialPorts.ActivationTarget(MATERIAL, null, null), activeMaterial,
                        FILE))));
        when(generations.active()).thenReturn(Optional.of(
                new IndexGeneration(GENERATION, "embed-model", 2, index, "ACTIVE")));
        ActiveScopeReader scopes = new ActiveScopeReader() {
            @Override
            public Map<UUID, IndexExecutionStore.ActiveScope> activeScopeDetails(
                    PublicationPort.Kind kind, Collection<UUID> subjectIds) {
                return Map.of(MATERIAL, activeScope);
            }

            @Override
            public Map<UUID, IndexExecutionStore.ActiveScope> verifiedScopes(
                    PublicationPort.Kind kind, Map<UUID, ExpectedScope> expected) {
                return Map.of(MATERIAL, activeScope);
            }
        };
        Map<SnapshotKey, EvidenceSnapshotStore.Row> rows = new HashMap<>();
        EvidenceSnapshotStore.Row firstRow = new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE,
                SOURCE_REVISION, "chunk-1", "Original explanation title",
                "Original PostgreSQL evidence one.", new EvidenceSearchPort.Locator("p=1", 0, 20),
                List.of());
        EvidenceSnapshotStore.Row secondRow = new EvidenceSnapshotStore.Row(MATERIAL, VERSION, FILE,
                SOURCE_REVISION, "chunk-2", "Original second title",
                "Original PostgreSQL evidence two.", new EvidenceSearchPort.Locator("p=2", 0, 20),
                List.of());
        EvidenceSnapshotStore.Row replacementRow = new EvidenceSnapshotStore.Row(MATERIAL, VERSION,
                FILE, SOURCE_REVISION, "chunk-replacement", "Changed ES title",
                "Replacement PostgreSQL evidence.", new EvidenceSearchPort.Locator("p=99", 0, 10),
                List.of());
        register(rows, firstRow);
        register(rows, secondRow);
        register(rows, replacementRow);
        when(snapshots.findMaterialSnapshot(any(), any(), anyLong(), any(), any()))
                .thenAnswer(invocation -> {
                    UUID materialId = invocation.getArgument(0);
                    UUID materialVersionId = invocation.getArgument(1);
                    Long publicationEpoch = invocation.getArgument(2);
                    String modelGeneration = invocation.getArgument(3);
                    String chunkKey = invocation.getArgument(4);
                    return Optional.ofNullable(rows.get(new SnapshotKey(materialId,
                            materialVersionId, publicationEpoch, modelGeneration, chunkKey)));
                });

        return new EvidenceSearchService(courses, materials, projection, generations, scopes, snapshots);
    }

    private static SearchIndex.Document materialChunk(String documentId, String chunkId,
            String title, String body, float[] vector) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("document_kind", "MATERIAL");
        fields.put("chunk_id", chunkId);
        fields.put("scope_key", SCOPE);
        fields.put("model_generation", GENERATION);
        fields.put("course_id", COURSE.toString());
        fields.put("content_id", CONTENT.toString());
        fields.put("section_id", SECTION.toString());
        fields.put("material_id", MATERIAL.toString());
        fields.put("material_version_id", VERSION.toString());
        fields.put("title", title);
        fields.put("body", body);
        fields.put("embedding", vector);
        return new SearchIndex.Document(documentId, fields);
    }

    private static void register(Map<SnapshotKey, EvidenceSnapshotStore.Row> rows,
            EvidenceSnapshotStore.Row row) {
        rows.put(new SnapshotKey(row.materialId(), row.materialVersionId(), PUBLICATION_EPOCH,
                GENERATION, row.chunkKey()), row);
    }

    static QaGenerationModelStageEntity activeStage(QaModelStageWorkerTest fixture) {
        UUID taskId = fixture.generation().activeModelTaskId();
        return fixture.stages().stream().filter(row -> row.taskId().equals(taskId))
                .findFirst().orElseThrow();
    }

    static GenerationPayloads.ModelTask modelTask(QaGenerationModelStageEntity row) {
        return new GenerationPayloads.ModelTask(row.taskId(), row.itemId(), row.dispatchNo(),
                DEFAULT_OPTIONS.frozen());
    }

    static GenerationPayloads.ModelCompleted completedReceipt(QaGenerationEntity generation,
            QaGenerationModelStageEntity row) {
        return new GenerationPayloads.ModelCompleted(row.taskId(), generation.id(),
                row.taskState().name(), row.resultRef());
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + name);
        }
        return value;
    }

    private static void removeIndex(URI origin, String username, String password, String index)
            throws IOException {
        String auth = Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        try (Rest5Client client = Rest5Client.builder(origin)
                .setDefaultHeaders(new BasicHeader[] {
                        new BasicHeader("Authorization", "Basic " + auth)}).build()) {
            assertThat(client.performRequest(new Request("DELETE", "/" + index)).getStatusCode())
                    .isIn(200, 404);
            assertThat(client.performRequest(new Request("HEAD", "/" + index)).getStatusCode())
                    .isEqualTo(404);
        }
    }

    private record SnapshotKey(UUID materialId, UUID materialVersionId, long publicationEpoch,
            String modelGeneration, String chunkKey) { }

    private static final class CountingSearch implements EvidenceSearchPort {
        private final EvidenceSearchPort delegate;
        private final AtomicInteger searches = new AtomicInteger();
        private final AtomicInteger restores = new AtomicInteger();

        private CountingSearch(EvidenceSearchPort delegate) {
            this.delegate = delegate;
        }

        @Override
        public ChannelResults searchByChannel(Query query) {
            searches.incrementAndGet();
            return delegate.searchByChannel(query);
        }

        @Override
        public List<Evidence> restore(List<CandidateRef> refs) {
            restores.incrementAndGet();
            return delegate.restore(refs);
        }

        @Override
        public ValidationResult lockEvidenceInTx(Revalidation request) {
            return delegate.lockEvidenceInTx(request);
        }

        @Override
        public ValidationResult validateLockedEvidenceInTx(Revalidation request) {
            return delegate.validateLockedEvidenceInTx(request);
        }

        private int searchCalls() {
            return searches.get();
        }

        private int restoreCalls() {
            return restores.get();
        }
    }
}
