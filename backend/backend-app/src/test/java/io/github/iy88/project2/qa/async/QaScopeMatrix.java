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
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.QaPublicationProbe;
import io.github.iy88.project2.qa.stream.QaPublicationProbe.PracticeCourse;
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
    private static final String SIBLING_FILE = "SiblingFileOnly";
    private static final String OTHER_FILE = "OtherFileOnly";
    private static final String OTHER_BODY = "OtherBodyOnly";
    private static final List<String> MARKERS = List.of(FILE, PUBLIC, FIRST, SECOND, SIBLING_FILE, OTHER_FILE, OTHER_BODY);
    private final UUID actor = UUID.randomUUID();
    private final UUID course;
    private final UUID content;
    private final UUID other = UUID.randomUUID();
    private final UUID otherContent = UUID.randomUUID();
    private final UUID section;
    private final UUID sibling = UUID.randomUUID();
    private final UUID material = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final UUID file = UUID.randomUUID();
    private final UUID common = UUID.randomUUID();
    private final UUID commonVersion = UUID.randomUUID();
    private final UUID commonFile = UUID.randomUUID();
    private final FileRef siblingFile = new FileRef();
    private final FileRef otherFile = new FileRef();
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

    private record FileRef(UUID material, UUID version, UUID file) {
        FileRef() {
            this(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        }
    }

    static void run(String index, SearchProjection projection) throws ClassNotFoundException {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var practices = QaPublicationProbe.practiceCourse(source);
        new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var matrix = new QaScopeMatrix(new JdbcTemplate(source), index, projection, practices);
            matrix.seed();
            matrix.compare(practices);
        });
    }

    private QaScopeMatrix(JdbcTemplate jdbc, String index, SearchProjection projection, PracticeCourse practices) {
        course = practices.course();
        content = practices.content();
        section = practices.section();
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
        when(courses.publishedBindings(org.mockito.ArgumentMatchers.anyInt())).thenCallRealMethod();
        when(courses.activeProjection(any(), any())).thenAnswer(call -> {
            List<UUID> ids = call.getArgument(0);
            return new CoursePorts.ActiveProjection(List.of(a, b).stream().filter(c -> ids.contains(c.courseId())).toList(),
                    bindings.stream().filter(item -> ids.contains(item.section().courseId())).toList(), List.of(), List.of());
        });
        var active = Map.of(material, active(material, version), common, active(common, commonVersion),
                siblingFile.material(), active(siblingFile.material(), siblingFile.version()),
                otherFile.material(), active(otherFile.material(), otherFile.version()));
        var fileIds = Map.of(material, file, common, commonFile,
                siblingFile.material(), siblingFile.file(), otherFile.material(), otherFile.file());
        when(materials.activeProjection(any())).thenAnswer(call -> {
            List<UUID> ids = call.getArgument(0);
            return ids.stream().map(active::get).toList();
        });
        when(((MaterialPorts.CourseActivation) materials).lockForEvidence(any())).thenAnswer(call -> {
            java.util.Collection<MaterialPorts.ActivationTarget> targets = call.getArgument(0);
            return Optional.of(targets.stream().map(target -> new MaterialPorts.ActivationEvidence(target,
                    active.get(target.materialId()), fileIds.get(target.materialId()))).toList());
        });
        add(fileChunk(material, version, file, FILE));
        add(fileChunk(common, commonVersion, commonFile, PUBLIC));
        add(fileChunk(siblingFile.material(), siblingFile.version(), siblingFile.file(), SIBLING_FILE));
        add(fileChunk(otherFile.material(), otherFile.version(), otherFile.file(), OTHER_FILE));
        add(body(course, content, section, FIRST));
        add(body(course, content, sibling, SECOND));
        add(body(other, otherContent, UUID.randomUUID(), OTHER_BODY));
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

    private void compare(PracticeCourse practices) {
        check(OriginType.DIRECT, null, null, null, FILE, PUBLIC);
        var refs = check(OriginType.COURSE, course, null, null, FILE, PUBLIC, FIRST, SECOND);
        check(OriginType.SECTION, course, section, null, FILE, FIRST);
        check(OriginType.MATERIAL, course, section, version, FILE, FIRST);
        check(OriginType.MATERIAL, course, null, version, FILE, PUBLIC, FIRST, SECOND);
        checkPractices(practices);
        continueAfterUnbinding();
        check(OriginType.COURSE, course, null, null, PUBLIC, FIRST, SECOND);
        check(OriginType.COURSE, other, null, null, FILE, OTHER_BODY);
        check(OriginType.DIRECT, null, null, null, FILE, PUBLIC);
        bindings.removeLast();
        check(OriginType.DIRECT, null, null, null, PUBLIC);
        jdbc.update("UPDATE search_index_attempt SET status = 'SUPERSEDED' WHERE subject_id = ?", course);
        var scope = new EvidenceSearchPort.Scope(course, null, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> search.restoreSections(scope, refs))
                .isInstanceOf(EvidenceSearchPort.Unavailable.class);
    }

    private void checkPractices(PracticeCourse practices) {
        var exclusive = List.of(
                new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(course, content, sibling), siblingFile.material()),
                new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(other, otherContent, null), otherFile.material()));
        bindings.addAll(exclusive);
        check(OriginType.COURSE, other, null, null, FILE, OTHER_BODY, OTHER_FILE);
        checkPractice(practices.coursePaper(), "Course", false, FILE, PUBLIC, SIBLING_FILE, FIRST, SECOND);
        checkPractice(practices.courseItem(), "Course", true, FILE, PUBLIC, SIBLING_FILE, FIRST, SECOND);
        checkPractice(practices.sectionPaper(), "Section", false, FILE, FIRST);
        checkPractice(practices.sectionItem(), "Section", true, FILE, FIRST);
        bindings.removeAll(exclusive);
    }

    private void checkPractice(QaPorts.OriginSnapshot origin, String target, boolean single, String... expected) {
        // All candidates fit. Ineligible passages must be excluded before ranking, not by the final cutoff.
        var budget = new RagPipeline.Budget(MARKERS.size(), 4000, 0, 0, 0);
        var first = new QaModelStageWorkerTest();
        first.setUp(budget);
        first.useOrigin(origin);
        generate(first);
        checkEvidence(first, target, expected);
        checkPaper(first.outboundText(), target, single);
        checkPaper(first.embeddedQueries().getFirst(), target, single);
        assertThat(first.outboundText()).contains("ScopeMetadata").containsOnlyOnce(target + "SecondStem")
                .endsWith("Explain X");
        assertThat(first.outboundText().contains("PracticeSection")).isEqualTo("Section".equals(target));

        String rewrite = String.join(" ", PUBLIC, SIBLING_FILE, SECOND, OTHER_FILE, OTHER_BODY);
        String plan = JsonMapper.builder().build().writeValueAsString(
                Map.of("subqueries", List.of(Map.of("query", rewrite))));
        var next = new QaModelStageWorkerTest();
        next.continueFrom(origin, first, budget, plan);
        generate(next);
        checkEvidence(next, target + " follow-up", expected);
        checkPaper(next.planningQuestion(), target, single);
        assertThat(next.embeddedQueries()).contains(rewrite);
        checkPaper(next.outboundText(), target, single);
        assertThat(next.outboundText()).startsWith(first.outboundText()).containsOnlyOnce(target + "SecondStem")
                .endsWith("Explain X again");
    }

    private static void checkPaper(String text, String target, boolean single) {
        String otherPaper = "Section".equals(target) ? "Course" : "Section";
        assertThat(text).contains(target + "SecondStem", target + "SecondA", target + "SecondB")
                .doesNotContain(otherPaper + "FirstStem", otherPaper + "FirstA", otherPaper + "FirstB",
                        otherPaper + "SecondStem", otherPaper + "SecondA", otherPaper + "SecondB",
                        "答案", "answerKey", "answer:", "<answer>", "answer&quot;", "\"answer\"");
        if (single) {
            assertThat(text).doesNotContain(target + "FirstStem", target + "FirstA", target + "FirstB");
        } else {
            assertThat(text).contains(target + "FirstStem", target + "FirstA", target + "FirstB");
        }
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
        next.continueFrom(origin, first, RagPipeline.Budget.defaults(), null);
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
        return checkEvidence(fixture, type.name(), expected);
    }

    private List<EvidenceSearchPort.SectionRef> checkEvidence(QaModelStageWorkerTest fixture, String type,
            String... expected) {
        assertThat(fixture.rankedTexts()).as("%s ranking", type).containsExactlyInAnyOrder(expected);
        for (String marker : MARKERS) {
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
        int stages = fixture.initialStage().stage() == GenerationStage.PLAN ? 4 : 3;
        for (int i = 0; i < stages; i++) {
            var stage = QaModelStageElasticsearchIT.activeStage(fixture);
            worker.processModel(stage.route(), fixture.modelTask(stage));
            assertThat(stage.taskState()).as("%s", stage.stage()).isEqualTo(TaskState.SUCCEEDED);
            worker.processCompleted(QaModelStageElasticsearchIT.completedReceipt(fixture.generation(), stage));
        }
    }
}
