package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.embedding.ModelCall;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class CourseSearchServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final UUID CATEGORY = UUID.randomUUID();
    private static final UUID TAG_ONE = UUID.randomUUID();
    private static final UUID TAG_TWO = UUID.randomUUID();
    private final UUID courseA = UUID.randomUUID();
    private final UUID contentA = UUID.randomUUID();
    private final UUID sectionA = UUID.randomUUID();
    private final UUID courseB = UUID.randomUUID();
    private final UUID contentB = UUID.randomUUID();
    private final UUID sectionB = UUID.randomUUID();
    private final UUID material = UUID.randomUUID();
    private final UUID materialVersion = UUID.randomUUID();

    @Test
    void anonymousQueryRunsOnlyPublicPaths() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(null, null, "图", null, 10);
        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(page.items()).allSatisfy(course -> {
            assertThat(course.match()).isNotNull();
            assertThat(course.match().sectionId()).isNull();
            assertThat(course.match().materialId()).isNull();
        });
        assertThat(fixture.projection.queries).hasSize(4);
        assertThat(fixture.projection.queries).allSatisfy(query ->
                assertThat(query.documentKinds()).doesNotContain("SECTION_BODY", "MATERIAL"));
        assertThat(fixture.materials.calls).isZero();
    }

    @Test
    void loggedQueryAddsBodyAndMaterialAndMapsMaterialToEachBoundCourse() {
        var fixture = fixture();
        fixture.projection.materialOnly = true;
        var page = fixture.service.sessionSearch(null, null, "资料", 1, 10);
        assertThat(page.items()).extracting(SearchDtos.CourseSearchResult::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(page.items()).allSatisfy(course -> {
            assertThat(course.match().kind()).isEqualTo("MATERIAL");
            assertThat(course.match().materialId()).isEqualTo(material);
            assertThat(course.match().sectionId()).isNotNull();
        });
        assertThat(fixture.projection.queries).hasSize(6);
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("MATERIAL")).hasSize(2);
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("SECTION_BODY")).hasSize(2);
    }

    @Test
    void anonymousPathsStartAllFourLegsBeforeAnyLegCompletes() {
        var fixture = fixture();
        fixture.projection.expectConcurrentLegs(4);

        var page = fixture.service.publicSearch(null, null, "图", null, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(4);
        float[] queryVector = fixture.projection.queries.getFirst().vector();
        assertThat(queryVector).containsExactly(1f, 0f, 0f);
        assertThat(fixture.projection.queries).allSatisfy(query ->
                assertThat(query.vector()).isSameAs(queryVector));
        assertThat(fixture.projection.queries).allSatisfy(query ->
                assertThat(query.documentKinds()).doesNotContain("SECTION_BODY", "MATERIAL"));
        assertThat(fixture.materials.calls).isZero();
    }

    @Test
    void loggedPathsStartAllSixLegsBeforeAnyLegCompletes() {
        var fixture = fixture();
        fixture.projection.expectConcurrentLegs(6);

        var page = fixture.service.sessionSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.CourseSearchResult::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(6);
        float[] queryVector = fixture.projection.queries.getFirst().vector();
        assertThat(queryVector).containsExactly(1f, 0f, 0f);
        assertThat(fixture.projection.queries).allSatisfy(query ->
                assertThat(query.vector()).isSameAs(queryVector));
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("MATERIAL")).hasSize(2);
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("SECTION_BODY")).hasSize(2);
    }

    @Test
    void materialLookupDoesNotDelayMetadataAndChapterLegs() throws Exception {
        var fixture = fixture();
        fixture.courses.blockMaterialProjection();
        fixture.projection.expectLegsStarted(4);
        var future = CompletableFuture.supplyAsync(
                () -> fixture.service.sessionSearch(null, null, "图", 1, 10));

        try {
            assertThat(fixture.courses.materialProjectionEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(fixture.projection.legsStarted.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            fixture.courses.releaseMaterialProjection();
        }

        var page = future.get(5, TimeUnit.SECONDS);
        assertThat(page.items()).extracting(SearchDtos.CourseSearchResult::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(6);
    }

    @Test
    void bodyHitIsVisibleOnlyAfterAuthentication() {
        var fixture = fixture();
        fixture.projection.bodyOnly = true;
        assertThat(fixture.service.publicSearch(null, null, "正文", null, 10).items()).isEmpty();
        var logged = fixture.service.sessionSearch(null, null, "正文", 1, 10);
        assertThat(logged.items()).hasSize(1);
        assertThat(logged.items().getFirst().match().kind()).isEqualTo("SECTION_CONTENT");
        assertThat(logged.items().getFirst().match().sectionId()).isEqualTo(sectionA);
    }

    @Test
    void tagFilterKeepsTheOrGroupAndDropsTheOtherCourse() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(CATEGORY, List.of(TAG_TWO), "图", null, 10);
        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
    }

    @Test
    void pendingPublicationKeepsTheOldFormalCourseScopeInRecall() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(null, null, "图", null, 10);
        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.projection.queries).isNotEmpty().allSatisfy(query -> {
            assertThat(query.scopes()).contains("scope-a", "scope-b");
            assertThat(query.scopes()).doesNotContain("scope-a-pending");
        });
    }

    @Test
    void pendingPublicationKeepsTheOldFormalMaterialScopeInRecall() {
        var fixture = fixture();
        fixture.projection.materialOnly = true;
        var page = fixture.service.sessionSearch(null, null, "资料", 1, 10);
        assertThat(page.items()).extracting(SearchDtos.CourseSearchResult::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("MATERIAL")).isNotEmpty().allSatisfy(query -> {
                    assertThat(query.scopes()).contains("scope-m");
                    assertThat(query.scopes()).doesNotContain("scope-m-pending");
                });
    }

    @Test
    void staleContentVersionCannotBeReturned() {
        var fixture = fixture();
        fixture.courses.changeCurrentVersion = true;
        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", null, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void oneFailedBranchMakesTheWholeSearchUnavailable() {
        var fixture = fixture();
        fixture.projection.failKnn = true;
        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", null, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void emptyKeywordUsesBrowseWithoutEmbeddingOrProjection() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(null, null, "   ", null, 10);
        assertThat(page.items()).hasSize(2);
        assertThat(fixture.model.calls).isZero();
        assertThat(fixture.projection.queries).isEmpty();
    }

    @Test
    void cursorIsBoundToTheFilterAndKeyword() {
        var fixture = fixture();
        var first = fixture.service.publicSearch(null, null, "图", null, 1);
        assertThat(first.items()).hasSize(1);
        assertThat(first.nextCursor()).isNotNull();
        var second = fixture.service.publicSearch(null, null, "图", first.nextCursor(), 1);
        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);
        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "另一个词", first.nextCursor(), 1))
                .isInstanceOf(SearchExceptions.InvalidSearchRequest.class);
    }

    @Test
    void categoriesAndTagsComeFromTheCurrentProjection() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(null, null, "图", null, 10);
        assertThat(page.items()).allSatisfy(course -> {
            assertThat(course.category().name()).isEqualTo("计算机");
            assertThat(course.tagIds()).containsAnyOf(TAG_ONE, TAG_TWO);
        });
    }


    @Test
    void eligibilityScanContinuesPastTwoHundredCourses() throws Exception {
        List<CoursePorts.ActiveCourse> many = new ArrayList<>();
        for (int index = 0; index < 205; index++) {
            many.add(active(UUID.randomUUID(), UUID.randomUUID(), 1,
                    index % 2 == 0 ? TAG_ONE : TAG_TWO, NOW.plusSeconds(index)));
        }
        var service = new CourseSearchService(new FakeCourses(many), null, null, null, null, null);
        var method = CourseSearchService.class.getDeclaredMethod("browseAllEligible", UUID.class, List.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        var result = (List<CoursePorts.BrowseCourse>) method.invoke(service, null, List.of());
        assertThat(result).hasSize(205);
    }

    @Test
    void queriesWithThePublishedModelAndDimensionsWhileNewSettingsArePending() {
        var fixture = fixture();
        assertThat(fixture.service.publicSearch(null, null, "图", null, 10).items()).isNotEmpty();
        assertThat(fixture.model.lastRequest.model()).isEqualTo("model");
        assertThat(fixture.model.lastRequest.dimensions()).isEqualTo(3);
    }

    @Test
    void rejectsReplacedMaterialWithUnchangedCourseAndBinding() {
        assertStaleMaterialRejected(UUID.randomUUID(), 1);
    }

    @Test
    void rejectsRepublishedMaterialWithSameVersion() {
        assertStaleMaterialRejected(materialVersion, 2);
    }

    private void assertStaleMaterialRejected(UUID version, long epoch) {
        var fixture = fixture();
        fixture.projection.materialOnly = true;
        fixture.materials.afterRecall = List.of(new MaterialPorts.ActiveMaterial(material, version, 1,
                epoch, "sha256:file", "讲义"));
        assertThatThrownBy(() -> fixture.service.sessionSearch(null, null, "资料", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThat(fixture.materials.calls).isEqualTo(3);
    }

    private Fixture fixture() {
        var courseAValue = active(courseA, contentA, 1, TAG_ONE, NOW.plusSeconds(20));
        var courseBValue = active(courseB, contentB, 1, TAG_TWO, NOW.plusSeconds(10));
        var courses = new FakeCourses(List.of(courseAValue, courseBValue));
        var materials = new FakeMaterials(List.of(new MaterialPorts.ActiveMaterial(material, materialVersion, 1,
                1, "sha256:file", "讲义")));
        var projection = new FakeProjection();
        // The second candidate in each list is verified but not yet published by the business slice.
        var scopes = new FakeScopes(Map.of(
                courseA, List.of(scope(contentA, 1, 1, "scope-a"),
                        scope(UUID.randomUUID(), 2, 2, "scope-a-pending")),
                courseB, List.of(scope(contentB, 1, 1, "scope-b")),
                material, List.of(scope(materialVersion, 1, 1, "scope-m"),
                        scope(UUID.randomUUID(), 2, 2, "scope-m-pending"))));
        var model = new FakeModel();
        var embedding = new EmbeddingService(model, new FakeAdmission(), new FakeRepository(),
                new EmbeddingSettings("dashscope", "pending-model", 4, 1000, "rag-chunks-gtest-", "pending",
                        "rag-chunks-gtest-pending"),
                Clock.fixed(NOW, ZoneOffset.UTC));
        var service = new CourseSearchService(courses, materials, embedding, projection, scopes,
                (GenerationReader) () -> java.util.Optional.of(new IndexGeneration("gtest", "model", 3,
                        "rag-chunks-gtest-gtest", "ACTIVE")));
        return new Fixture(service, courses, materials, projection, model);
    }

    private static ScopedCandidate scope(UUID candidateId, long epoch, long attempt, String indexScope) {
        return new ScopedCandidate(candidateId, epoch,
                new IndexExecutionStore.ActiveScope(candidateId, epoch, attempt, "gtest", 3, indexScope));
    }

    private record ScopedCandidate(UUID candidateId, long publicationEpoch,
            IndexExecutionStore.ActiveScope scope) { }

    private CoursePorts.ActiveCourse active(UUID courseId, UUID contentId, long epoch, UUID tag,
            Instant firstPublishedAt) {
        return new CoursePorts.ActiveCourse(courseId, contentId, epoch, firstPublishedAt, CATEGORY, List.of(tag));
    }

    private record Fixture(CourseSearchService service, FakeCourses courses, FakeMaterials materials,
            FakeProjection projection, FakeModel model) { }

    private final class FakeCourses implements CoursePorts {
        private final List<ActiveCourse> active;
        private final CountDownLatch materialProjectionEntered = new CountDownLatch(1);
        private final CountDownLatch releaseMaterialProjection = new CountDownLatch(1);
        private boolean changeCurrentVersion;
        private boolean blockMaterialProjection;
        private int projectionCalls;

        private FakeCourses(List<ActiveCourse> active) {
            this.active = active;
        }

        void blockMaterialProjection() {
            blockMaterialProjection = true;
        }

        void releaseMaterialProjection() {
            releaseMaterialProjection.countDown();
        }

        @Override
        public ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds) {
            projectionCalls++;
            if (blockMaterialProjection && projectionCalls == 2) {
                materialProjectionEntered.countDown();
                try {
                    if (!releaseMaterialProjection.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("material projection was not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("interrupted while waiting for material projection", interrupted);
                }
            }
            List<ActiveCourse> selected = active.stream()
                    .filter(course -> courseIds.isEmpty() || courseIds.contains(course.courseId()))
                    .map(course -> changeCurrentVersion && projectionCalls >= 2 && course.courseId().equals(courseA)
                            ? new ActiveCourse(course.courseId(), UUID.randomUUID(), course.publicationEpoch() + 1,
                                    course.firstPublishedAt(), course.categoryId(), course.tagIds())
                            : course)
                    .toList();
            var bindings = selected.stream().map(course -> new Binding(UUID.randomUUID(),
                    new SectionContext(course.courseId(), course.contentId(),
                            course.courseId().equals(courseA) ? sectionA : sectionB), material)).toList();
            return new ActiveProjection(selected, bindings,
                    List.of(new DirectoryEntry(CATEGORY, "计算机")), List.of());
        }

        @Override
        public BrowsePage browse(BrowseFilter filter) {
            List<BrowseCourse> items = active.stream()
                    .filter(course -> filter.categoryId() == null || filter.categoryId().equals(course.categoryId()))
                    .filter(course -> filter.tagIds() == null || filter.tagIds().isEmpty()
                            || !java.util.Collections.disjoint(filter.tagIds(), course.tagIds()))
                    .map(this::browseCourse).toList();
            int offset = filter.cursor() == null ? 0 : Integer.parseInt(filter.cursor());
            int end = Math.min(items.size(), offset + filter.limit());
            return new BrowsePage(items.subList(offset, end), end < items.size() ? Integer.toString(end) : null);
        }

        private BrowseCourse browseCourse(ActiveCourse course) {
            return new BrowseCourse(course, course.courseId().equals(courseA) ? "课程 A" : "课程 B",
                    "简介", null);
        }

        @Override
        public FrozenCourse frozenForIndex(PublicationPort.ExecutionKey execution) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SectionReference resolveReference(Subject viewer, SectionContext section, UUID referenceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void requireDraftAccess(Subject viewer, DraftAccessContext draft) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SectionReference resolveDraftReference(Subject viewer, DraftAccessContext draft, UUID sectionId,
                UUID referenceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TakedownImpact takedownImpact(UUID materialId, UUID materialVersionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TakedownImpact recheckAndApplyTakedown(UUID materialId, UUID materialVersionId,
                String expectedFingerprint) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeMaterials implements MaterialPorts {
        private final List<ActiveMaterial> active;
        private int calls;

        private List<ActiveMaterial> afterRecall;

        private FakeMaterials(List<ActiveMaterial> active) {
            this.active = active;
        }

        @Override
        public List<ActiveMaterial> activeProjection(List<UUID> materialIds) {
            calls++;
            var versions = calls > 1 && afterRecall != null ? afterRecall : active;
            return versions.stream().filter(material -> materialIds.contains(material.materialId())).toList();
        }

        @Override
        public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution) {
            throw new UnsupportedOperationException();
        }
    }

    private final class FakeProjection implements SearchProjection {
        private final List<Query> queries = new CopyOnWriteArrayList<>();
        private CyclicBarrier legBarrier;
        private CountDownLatch legsStarted;
        private boolean materialOnly;
        private boolean bodyOnly;
        private boolean metadataOnlyOne;
        private boolean failKnn;

        @Override
        public void ensureIndex(String index, int dimensions) {
        }

        @Override
        public boolean exists(String index) {
            return true;
        }

        @Override
        public void write(String index, List<io.github.iy88.project2.search.SearchIndex.Document> documents) {
        }

        @Override
        public void refresh(String index) {
        }

        void expectConcurrentLegs(int count) {
            legBarrier = new CyclicBarrier(count);
        }

        void expectLegsStarted(int count) {
            legsStarted = new CountDownLatch(count);
        }

        @Override
        public List<Hit> bm25(String index, Query query) {
            legStarted(query);
            if (materialOnly) {
                return query.documentKinds().contains("MATERIAL") ? List.of(materialHit()) : List.of();
            }
            if (bodyOnly) {
                return query.documentKinds().contains("SECTION_BODY")
                        ? List.of(hit("SECTION_BODY", courseA, contentA, sectionA, null, null, "节", "正文"))
                        : List.of();
            }
            if (metadataOnlyOne) {
                return query.documentKinds().contains("COURSE_METADATA")
                        ? List.of(hit("COURSE_METADATA", courseA, contentA, null, null, null, "课程 A", "图"))
                        : List.of();
            }
            if (query.documentKinds().contains("COURSE_METADATA")) {
                return List.of(hit("COURSE_METADATA", courseA, contentA, null, null, null, "课程 A", "图"));
            }
            if (query.documentKinds().contains("COURSE_OUTLINE")) {
                return List.of(hit("COURSE_OUTLINE", courseB, contentB, sectionB, null, null, "章", "图"));
            }
            return List.of();
        }

        @Override
        public List<Hit> knn(String index, Query query) {
            legStarted(query);
            if (failKnn) {
                throw new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "synthetic");
            }
            if (materialOnly || bodyOnly || metadataOnlyOne) {
                return List.of();
            }
            if (query.documentKinds().contains("COURSE_METADATA")) {
                return List.of(hit("COURSE_METADATA", courseB, contentB, null, null, null, "课程 B", "图"));
            }
            return List.of();
        }

        @Override
        public Manifest verify(String index, String scope) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int deleteScope(String index, String scope) {
            return 0;
        }

        private void legStarted(Query query) {
            queries.add(query);
            if (legsStarted != null) {
                legsStarted.countDown();
            }
            if (legBarrier == null) {
                return;
            }
            try {
                legBarrier.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for concurrent legs", interrupted);
            } catch (BrokenBarrierException | TimeoutException failure) {
                throw new AssertionError("not all expected query legs started concurrently", failure);
            }
        }

        private Hit materialHit() {
            return hit("MATERIAL", courseA, null, sectionA, material, materialVersion, "讲义", "资料");
        }

        private Hit hit(String kind, UUID course, UUID content, UUID section, UUID hitMaterial, UUID version,
                String title, String body) {
            return new Hit(UUID.randomUUID().toString(), UUID.randomUUID().toString(), kind, course.toString(),
                    content == null ? null : content.toString(), section == null ? null : section.toString(),
                    hitMaterial == null ? null : hitMaterial.toString(),
                    version == null ? null : version.toString(), title, body, "", "SOURCE", "locator", 1.0);
        }
    }

    private static final class FakeScopes implements ActiveScopeReader {
        private final Map<UUID, List<ScopedCandidate>> scopes;

        private FakeScopes(Map<UUID, List<ScopedCandidate>> scopes) {
            this.scopes = scopes;
        }

        @Override
        public Map<UUID, IndexExecutionStore.ActiveScope> activeScopeDetails(PublicationPort.Kind kind,
                Collection<UUID> subjectIds) {
            Map<UUID, IndexExecutionStore.ActiveScope> result = new HashMap<>();
            for (UUID id : subjectIds) {
                List<ScopedCandidate> candidates = scopes.get(id);
                if (candidates != null && !candidates.isEmpty()) {
                    result.put(id, candidates.getLast().scope());
                }
            }
            return result;
        }

        @Override
        public Map<UUID, IndexExecutionStore.ActiveScope> verifiedScopes(PublicationPort.Kind kind,
                Map<UUID, ExpectedScope> expected) {
            Map<UUID, IndexExecutionStore.ActiveScope> result = new HashMap<>();
            for (Map.Entry<UUID, ExpectedScope> entry : expected.entrySet()) {
                List<ScopedCandidate> candidates = scopes.get(entry.getKey());
                if (candidates == null) {
                    continue;
                }
                candidates.stream()
                        .filter(candidate -> candidate.candidateId()
                                .equals(entry.getValue().candidateId())
                                && candidate.publicationEpoch() == entry.getValue().publicationEpoch())
                        .findFirst()
                        .ifPresent(candidate -> result.put(entry.getKey(), candidate.scope()));
            }
            return result;
        }
    }

    private static final class FakeAdmission implements EmbeddingAdmissionPort {
        @Override
        public Admission acquire(UUID attemptId, long inputUnits) {
            return new Allocated(attemptId, NOW, NOW.plusSeconds(1), NOW.plusSeconds(2));
        }

        @Override
        public void release(UUID permitId) {
        }
    }

    private static final class FakeModel implements TextEmbeddingModel {
        private final float[] vector = new float[] {1, 0, 0};
        private int calls;
        private Request lastRequest;

        @Override
        public Result embed(Request request) {
            calls++;
            lastRequest = request;
            return new Result("request", 1L, 1L, List.of(new Item(0, vector)));
        }
    }

    private static final class FakeRepository implements ModelCallRepository {
        @Override
        public void prepare(ModelCall call) {
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode) {
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, Position cursor, int limit) {
            return List.of();
        }

        @Override
        public List<ModelCall> all(ModelUsagePort.Filter filter) {
            return List.of();
        }

        @Override
        public long count(ModelUsagePort.Filter filter) {
            return 0;
        }

        @Override
        public Instant asOf() {
            return NOW;
        }
    }
}
