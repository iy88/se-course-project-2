package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaPorts.OriginType;
import io.github.iy88.project2.qa.access.QaSourceAccess;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.search.SearchIndex;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.evidence.JdbcEvidenceSnapshotStore;
import io.github.iy88.project2.search.index.IndexAttempt;
import io.github.iy88.project2.search.index.IndexDocument;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.search.index.IndexWakeSignal;
import io.github.iy88.project2.search.query.EvidenceSearchService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.mockito.ArgumentCaptor;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Real search snapshots and model stages with controlled course bindings and model responses. */
final class QaScopeMatrix {
    private static final String GEN = "scope-gen";
    private static final String FILE = "SharedFileOnly";
    private static final String FIRST = "FirstBodyOnly";
    private static final String SECOND = "SecondBodyOnly";
    private static final String PUBLIC = "PublicFileOnly";
    private final UUID actor = UUID.randomUUID();
    private final UUID course = UUID.randomUUID();
    private final UUID content = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID otherContent = UUID.randomUUID();
    private final UUID section = UUID.randomUUID();
    private final UUID sibling = UUID.randomUUID();
    private final UUID material = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final UUID file = UUID.randomUUID();
    private final UUID common = UUID.randomUUID();
    private final UUID commonVersion = UUID.randomUUID();
    private final UUID commonFile = UUID.randomUUID();
    private final CoursePorts courses = mock(CoursePorts.class);
    private final MaterialPorts materials = mock(MaterialPorts.class,
            withSettings().extraInterfaces(MaterialPorts.CourseActivation.class));
    private final JdbcTemplate jdbc;
    private final SearchProjection projection;
    private final String index;
    private final EvidenceSearchService search;
    private final QaSourceAccess origins;
    private final List<SearchIndex.Document> documents = new ArrayList<>();
    private final List<CoursePorts.Binding> bindings = new ArrayList<>();

    static void run(String index, SearchProjection projection) {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var matrix = new QaScopeMatrix(new JdbcTemplate(source), index, projection);
            matrix.seed();
            matrix.compare();
        });
    }

    private QaScopeMatrix(JdbcTemplate jdbc, String index, SearchProjection projection) {
        this.jdbc = jdbc;
        this.index = index;
        this.projection = projection;
        var scopes = new IndexExecutionStore(jdbc, Clock.systemUTC(), mock(RuntimeStateStore.class),
                IndexWakeSignal.NONE, event -> { });
        search = new EvidenceSearchService(courses, materials, projection,
                () -> Optional.of(new IndexGeneration(GEN, "embed-model", 2, index, "ACTIVE")),
                scopes, new JdbcEvidenceSnapshotStore(jdbc));
        var titles = mock(LearningPorts.CourseRecordTitles.class);
        when(titles.readCurrentTitles(any(), any(), any())).thenReturn(new LearningPorts.CourseTitles(
                Map.of(course, "A", other, "B"), Map.of(new LearningPorts.SectionKey(course, section), "First")));
        var sources = mock(MaterialSourcePorts.class);
        when(sources.findVersionSnapshot(version)).thenReturn(Optional.of(new MaterialSourcePorts.VersionSnapshot(
                material, version, file, "notes.pdf", "application/pdf", UUID.randomUUID(), "Notes", null,
                Instant.EPOCH, "AVAILABLE", "fingerprint", 1L, "hash", true)));
        when(sources.isOpenable(version)).thenReturn(new MaterialSourcePorts.Openable(true, null));
        origins = new QaSourceAccess(courses, titles, sources);
    }

    private void seed() {
        var a = new CoursePorts.ActiveCourse(course, content, 1L, Instant.EPOCH, null, List.of());
        var b = new CoursePorts.ActiveCourse(other, otherContent, 1L, Instant.EPOCH, null, List.of());
        bindings.add(new CoursePorts.Binding(UUID.randomUUID(), new CoursePorts.SectionContext(course, content, section), material));
        bindings.add(new CoursePorts.Binding(UUID.randomUUID(), new CoursePorts.SectionContext(course, content, null), common));
        bindings.add(new CoursePorts.Binding(UUID.randomUUID(), new CoursePorts.SectionContext(other, otherContent, null), material));
        when(courses.browse(any())).thenReturn(new CoursePorts.BrowsePage(List.of(
                new CoursePorts.BrowseCourse(a, "A", "", null), new CoursePorts.BrowseCourse(b, "B", "", null)), null));
        when(courses.activeProjection(any(), any())).thenAnswer(call -> {
            List<UUID> ids = call.getArgument(0);
            return new CoursePorts.ActiveProjection(List.of(a, b).stream().filter(c -> ids.contains(c.courseId())).toList(),
                    bindings.stream().filter(item -> ids.contains(item.section().courseId())).toList(), List.of(), List.of());
        });
        var active = Map.of(material, active(material, version), common, active(common, commonVersion));
        when(materials.activeProjection(any())).thenAnswer(call -> {
            List<UUID> ids = call.getArgument(0);
            return ids.stream().map(active::get).toList();
        });
        when(((MaterialPorts.CourseActivation) materials).lockAndValidate(any())).thenAnswer(call -> {
            java.util.Collection<MaterialPorts.ActivationTarget> targets = call.getArgument(0);
            return Optional.of(targets.stream().map(target -> new MaterialPorts.ActivationEvidence(target,
                    active.get(target.materialId()), material.equals(target.materialId()) ? file : commonFile)).toList());
        });
        add(fileChunk(material, version, file, FILE));
        add(fileChunk(common, commonVersion, commonFile, PUBLIC));
        add(body(course, content, section, FIRST));
        add(body(course, content, sibling, SECOND));
        add(body(other, otherContent, UUID.randomUUID(), "OtherBodyOnly"));
        projection.write(index, documents);
        projection.refresh(index);
    }

    private static MaterialPorts.ActiveMaterial active(UUID id, UUID version) {
        return new MaterialPorts.ActiveMaterial(id, version, 3L, 1L, "fingerprint", "Notes");
    }

    private static IndexDocument fileChunk(UUID material, UUID version, UUID file, String text) {
        return new IndexDocument(text, "MATERIAL", null, null, null, material, version, file, "Notes",
                "Explain X", null, "PDF", "p=1", text, Map.of("fileId", file.toString(), "unitRef", "p=1"));
    }

    private static IndexDocument body(UUID course, UUID content, UUID section, String text) {
        return new IndexDocument(text, "SECTION_BODY", course, content, section, null, null, null,
                "Course", "Explain X", "Section", "SECTION", "s=1", text, Map.of());
    }

    private void add(IndexDocument doc) {
        boolean body = doc.courseId() != null;
        var kind = body ? PublicationPort.Kind.COURSE : PublicationPort.Kind.MATERIAL;
        UUID subject = body ? doc.courseId() : doc.materialId();
        UUID candidate = body ? doc.contentId() : doc.materialVersionId();
        String scope = "qa-" + subject;
        jdbc.update("""
                INSERT INTO search_index_attempt (kind, subject_id, candidate_id, publication_epoch, attempt,
                  input_digest, status, model_generation, vector_dimensions, index_scope, source_revision)
                VALUES (?, ?, ?, 1, 1, 'digest', 'VERIFIED', ?, 2, ?, 3) ON CONFLICT DO NOTHING
                """, kind.name(), subject, candidate, GEN, scope);
        jdbc.update("""
                INSERT INTO search_active_scope (subject_kind, subject_id, candidate_id, publication_epoch, attempt,
                  model_generation, vector_dimensions, index_scope)
                VALUES (?, ?, ?, 1, 1, ?, 2, ?) ON CONFLICT DO NOTHING
                """, kind.name(), subject, candidate, GEN, scope);
        var mapper = JsonMapper.builder().build();
        jdbc.update("""
                INSERT INTO search_vector_snapshot (kind, subject_id, candidate_id, publication_epoch, model_generation,
                  chunk_key, input_digest, model_id, vector_dimensions, embedding, title, text_content, locator, projection_document)
                VALUES (?, ?, ?, 1, ?, ?, 'digest', 'embed-model', 2, '[0.5,0.25]', ?, ?, CAST(? AS jsonb), CAST(? AS jsonb))
                """, kind.name(), subject, candidate, GEN, doc.chunkKey(), doc.title(), doc.embeddingText(),
                mapper.writeValueAsString(doc.locator()), mapper.writeValueAsString(doc));
        var attempt = new IndexAttempt(kind, subject, candidate, 1, 1, "digest", null, 3L, null, "VERIFIED",
                GEN, scope, 2, null, null, null, null, null, null);
        documents.add(new SearchIndex.Document(doc.documentId(GEN, scope),
                doc.fields(attempt, GEN, scope, new float[] {0.5f, 0.25f})));
    }

    private void compare() {
        check(OriginType.DIRECT, null, null, null, FILE, PUBLIC);
        var refs = check(OriginType.COURSE, course, null, null, FILE, PUBLIC, FIRST, SECOND);
        check(OriginType.SECTION, course, section, null, FILE, FIRST);
        check(OriginType.MATERIAL, course, section, version, FILE, FIRST);
        check(OriginType.MATERIAL, course, null, version, FILE, PUBLIC, FIRST, SECOND);
        continueAfterUnbinding();
        check(OriginType.COURSE, course, null, null, PUBLIC, FIRST, SECOND);
        check(OriginType.COURSE, other, null, null, FILE, "OtherBodyOnly");
        check(OriginType.DIRECT, null, null, null, FILE, PUBLIC);
        bindings.removeLast();
        check(OriginType.DIRECT, null, null, null, PUBLIC);
        jdbc.update("UPDATE search_index_attempt SET status = 'SUPERSEDED' WHERE subject_id = ?", course);
        var scope = new EvidenceSearchPort.Scope(course, null, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> search.restoreSections(scope, refs))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    private void continueAfterUnbinding() {
        var origin = origins.verifyOrigin(actor, OriginType.COURSE, course, null, null);
        var first = new QaModelStageWorkerTest();
        first.setUp();
        first.useOrigin(origin);
        first.rankOnly(FILE);
        generate(first);
        assertThat(first.outboundText()).contains(FILE).doesNotContain(FIRST, SECOND, PUBLIC);

        bindings.removeFirst();
        var next = new QaModelStageWorkerTest();
        next.setUp();
        next.continueFrom(origin, first);
        generate(next);
        assertThat(next.rankedTexts()).containsExactlyInAnyOrder(PUBLIC, FIRST, SECOND);
        assertThat(next.outboundText()).startsWith(first.outboundText())
                .containsOnlyOnce(FILE).contains(PUBLIC, FIRST, SECOND);
        var payload = ArgumentCaptor.forClass(StreamEvents.Sources.class);
        verify(next.streams()).sources(any(), payload.capture());
        assertThat(payload.getValue().sourceSummaries()).extracting(item -> item.materialVersionId())
                .containsExactly(commonVersion);
    }

    private List<EvidenceSearchPort.SectionRef> check(OriginType type, UUID id, UUID from, UUID selected,
            String... expected) {
        var fixture = new QaModelStageWorkerTest();
        fixture.setUp();
        fixture.useOrigin(origins.verifyOrigin(actor, type, id, from, selected));
        generate(fixture);
        assertThat(fixture.rankedTexts()).as("%s ranking", type).containsExactlyInAnyOrder(expected);
        for (String marker : List.of(FILE, PUBLIC, FIRST, SECOND, "OtherBodyOnly")) {
            assertThat(fixture.outboundText().contains(marker)).as("%s outbound %s", type, marker)
                    .isEqualTo(List.of(expected).contains(marker));
        }
        var payload = ArgumentCaptor.forClass(StreamEvents.Sources.class);
        verify(fixture.streams()).sources(any(), payload.capture());
        var sources = payload.getValue();
        assertThat(sources.sections().size() + sources.sourceSummaries().size()).isEqualTo(expected.length);
        fixture.assertAdmittedSections(sources.sections());
        return sources.sections();
    }

    private void generate(QaModelStageWorkerTest fixture) {
        var worker = fixture.workerWithSearch(search);
        for (int i = 0; i < 3; i++) {
            var stage = QaModelStageElasticsearchIT.activeStage(fixture);
            worker.processModel(stage.route(), QaModelStageElasticsearchIT.modelTask(stage));
            assertThat(stage.taskState()).as("%s", stage.stage()).isEqualTo(TaskState.SUCCEEDED);
            worker.processCompleted(QaModelStageElasticsearchIT.completedReceipt(fixture.generation(), stage));
        }
    }
}
