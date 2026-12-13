package io.github.iy88.project2.search.query;

import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeAdmission;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeMaterials;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeModel;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeProjection;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeRepository;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeScopes;
import static io.github.iy88.project2.search.query.SearchTestDoubles.ScopedCandidate;
import static io.github.iy88.project2.search.query.SearchTestDoubles.TestIds;
import static io.github.iy88.project2.search.query.SearchTestDoubles.hit;
import static io.github.iy88.project2.search.query.SearchTestDoubles.scope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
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
    private final TestIds ids = new TestIds(courseA, contentA, sectionA, courseB, contentB, sectionB, material,
            materialVersion, CATEGORY);

    @Test
    void anonymousQueryRunsOnlyPublicPaths() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(null, null, "图", 1, 10);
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

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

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
        assertThat(fixture.service.publicSearch(null, null, "正文", 1, 10).items()).isEmpty();
        var logged = fixture.service.sessionSearch(null, null, "正文", 1, 10);
        assertThat(logged.items()).hasSize(1);
        assertThat(logged.items().getFirst().match().kind()).isEqualTo("SECTION_CONTENT");
        assertThat(logged.items().getFirst().match().sectionId()).isEqualTo(sectionA);
    }

    @Test
    void tagFilterKeepsTheOrGroupAndDropsTheOtherCourse() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(CATEGORY, List.of(TAG_TWO), "图", 1, 10);
        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
    }

    @Test
    void pendingPublicationKeepsTheOldFormalCourseScopeInRecall() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(null, null, "图", 1, 10);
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
        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void oneFailedBranchMakesTheWholeSearchUnavailable() {
        var fixture = fixture();
        fixture.projection.failKnn = true;
        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void emptyKeywordUsesBrowseWithoutEmbeddingOrProjection() {
        var fixture = fixture();
        var page = fixture.service.publicBrowse(null, null, null, 10);
        assertThat(page.items()).hasSize(2);
        assertThat(fixture.model.calls).isZero();
        assertThat(fixture.projection.queries).isEmpty();
    }

    @Test
    void theSameScopeKeepsPaginationStableAcrossPages() {
        var fixture = fixture();
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.items()).hasSize(1);
        assertThat(first.total()).isEqualTo(2);
        assertThat(first.hasNext()).isTrue();
        var second = fixture.service.publicSearch(null, null, "图", 2, 1);
        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);
        assertThat(second.hasNext()).isFalse();
        assertThat(fixture.model.calls).isEqualTo(1);
    }

    @Test
    void theSameIndexVersionPinsPagingAndAChangedVersionRestartsAtPageOne() {
        var fixture = fixture();
        ranked(fixture, courseA, contentA, "a", courseB, contentB, "b");
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.page()).isEqualTo(1);
        assertThat(first.indexVersion()).isNotBlank();
        assertThat(first.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);

        var second = fixture.service.publicSearch(null, null, "图", 2, 1, first.indexVersion());

        assertThat(second.page()).isEqualTo(2);
        assertThat(second.indexVersion()).isEqualTo(first.indexVersion());
        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(1);

        fixture.revision.incrementAndGet();
        ranked(fixture, courseB, contentB, "b", courseA, contentA, "a");
        var restarted = fixture.service.publicSearch(null, null, "图", 2, 1, first.indexVersion());

        assertThat(restarted.page()).isEqualTo(1);
        assertThat(restarted.indexVersion()).isNotEqualTo(first.indexVersion());
        assertThat(restarted.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void anotherRequestsFreshSnapshotStillResetsAnOlderVersionPageToPageOne() {
        var fixture = fixture();
        ranked(fixture, courseA, contentA, "a", courseB, contentB, "b");
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);

        fixture.revision.incrementAndGet();
        ranked(fixture, courseB, contentB, "b", courseA, contentA, "a");
        var refreshed = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(refreshed.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);

        // The fresh snapshot was published by another request; this client still holds the old version.
        var oldPage = fixture.service.publicSearch(null, null, "图", 2, 1, first.indexVersion());

        assertThat(oldPage.page()).isEqualTo(1);
        assertThat(oldPage.indexVersion()).isEqualTo(refreshed.indexVersion());
        assertThat(oldPage.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void anOlderVersionPageBeyondTheNewRankingRestartsAtPageOne() {
        var fixture = fixture();
        ranked(fixture, courseA, contentA, "a", courseB, contentB, "b");
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);

        // The new ranking has one item, so page two would be out of range if it were checked first.
        fixture.revision.incrementAndGet();
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseB, contentB, null, 0.9, "b")));
        var restarted = fixture.service.publicSearch(null, null, "图", 2, 1, first.indexVersion());

        assertThat(restarted.page()).isEqualTo(1);
        assertThat(restarted.total()).isEqualTo(1);
        assertThat(restarted.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void aRetryComparesThePageAgainstTheLatestVersionAfterAVerificationMove() {
        UUID courseC = UUID.randomUUID();
        UUID contentC = UUID.randomUUID();
        var fixture = threeCourses(courseC, contentC);
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseA, contentA, null, 0.9, "a"),
                hit("COURSE_METADATA", courseB, contentB, null, 0.8, "b"),
                hit("COURSE_METADATA", courseC, contentC, null, 0.7, "c")));
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of());
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);

        int verification = fixture.courses.projectionCalls + 1;
        fixture.courses.onProjection = calls -> {
            if (calls == verification) {
                fixture.revision.incrementAndGet();
            }
        };
        // The rebuild after the move ranks C first, so a stale page two would return A instead.
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseC, contentC, null, 0.9, "c"),
                hit("COURSE_METADATA", courseA, contentA, null, 0.8, "a"),
                hit("COURSE_METADATA", courseB, contentB, null, 0.7, "b")));

        var restarted = fixture.service.publicSearch(null, null, "图", 2, 1, first.indexVersion());

        assertThat(restarted.page()).isEqualTo(1);
        assertThat(restarted.indexVersion()).isNotEqualTo(first.indexVersion());
        assertThat(restarted.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseC);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void categoriesAndTagsComeFromTheCurrentProjection() {
        var fixture = fixture();
        var page = fixture.service.publicSearch(null, null, "图", 1, 10);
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
        var method = CourseEligibility.class.getDeclaredMethod("browseAll", UUID.class, List.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        var result = (List<CoursePorts.BrowseCourse>) method.invoke(
                new CourseEligibility(new FakeCourses(many), null), null, List.of());
        assertThat(result).hasSize(205);
    }

    @Test
    void queriesWithThePublishedModelAndDimensionsWhileNewSettingsArePending() {
        var fixture = fixture();
        assertThat(fixture.service.publicSearch(null, null, "图", 1, 10).items()).isNotEmpty();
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

    @Test
    void aCourseWithoutVerifiedScopeIsNotReportedAsNoMatch() {
        var fixture = fixture(scopes -> scopes.remove(courseB));

        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        // Eligibility is read once more before failing closed; nothing is asked of the index.
        assertThat(fixture.courses.browseCalls).isEqualTo(2);
        assertThat(fixture.projection.queries).isEmpty();
    }

    @Test
    void aScopeOfAnotherModelGenerationOrDimensionLeavesTheCourseUncovered() {
        var previousGeneration = new ScopedCandidate(contentA, 1,
                generation -> new IndexExecutionStore.ActiveScope(contentA, 1, 1, generation + "-previous", 3,
                        "scope-a"));
        var otherDimension = new ScopedCandidate(contentB, 1,
                generation -> new IndexExecutionStore.ActiveScope(contentB, 1, 1, generation, 768, "scope-b"));
        var fixture = fixture(scopes -> {
            scopes.put(courseA, List.of(previousGeneration));
            scopes.put(courseB, List.of(otherDimension));
        });

        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThat(fixture.projection.queries).isEmpty();
    }

    @Test
    void aBoundMaterialWithoutVerifiedScopeIsNotSkippedSilently() {
        var fixture = fixture(scopes -> scopes.put(material, List.of()));

        assertThatThrownBy(() -> fixture.service.sessionSearch(null, null, "资料", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void aCourseBehindTheChunksOfAnotherCourseIsStillRecalled() {
        var fixture = fixture();
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> {
            // The first read is filled by course A alone; course B only appears behind it.
            int count = limit <= 200 ? 200 : 201;
            return java.util.stream.IntStream.range(0, count)
                    .mapToObj(index -> hit("COURSE_OUTLINE", index < 200 ? courseA : courseB,
                            index < 200 ? contentA : contentB, sectionB, 1.0 - index / 10_000.0, "chunk-" + index))
                    .toList();
        });

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("COURSE_OUTLINE") && query.candidates() == 800)
                .extracting(SearchProjection.Query::limit).containsExactly(400);
    }

    @Test
    void aFullScanWindowFilledByDuplicateChunksFailsClosed() {
        var fixture = fixture();
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> java.util.stream.IntStream.range(0, limit)
                .mapToObj(index -> hit("COURSE_OUTLINE", courseA, contentA, sectionA,
                        1.0 - index / 10_000.0, "chunk-" + index))
                .toList());

        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        // The 801st hit of course B is never read because the leg stops at the 800-document window.
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("COURSE_OUTLINE") && query.limit() == 800).isNotEmpty();
    }

    @Test
    void aShortRecallPageKeepsItsFewDistinctCourses() {
        var fixture = fixture();
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseA, contentA, null, 0.9, "a1"),
                hit("COURSE_METADATA", courseA, contentA, null, 0.8, "a2"),
                hit("COURSE_METADATA", courseB, contentB, null, 0.7, "b1")));

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.projection.queries).filteredOn(query ->
                query.documentKinds().contains("COURSE_METADATA")).extracting(SearchProjection.Query::limit)
                .containsOnly(200);
    }

    @Test
    void equalScoresKeepAFixedOrder() {
        UUID courseC = UUID.randomUUID();
        UUID contentC = UUID.randomUUID();
        var fixture = threeCourses(courseC, contentC);
        // Only the metadata path answers, so the order comes from this leg alone.
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseA, contentA, null, 1.0, "c"),
                hit("COURSE_METADATA", courseB, contentB, null, 1.0, "a"),
                hit("COURSE_METADATA", courseC, contentC, null, 1.0, "b")));

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactly(courseB, courseC, courseA);
    }

    @Test
    void repeatedChunksOfACourseDoNotTakeRankPlaces() {
        UUID courseC = UUID.randomUUID();
        UUID contentC = UUID.randomUUID();
        var fixture = threeCourses(courseC, contentC);
        // Only the metadata path answers; course A leads while its repeated chunks leave course B at rank four.
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseA, contentA, null, 0.9, "a1"),
                hit("COURSE_METADATA", courseA, contentA, null, 0.8, "a2"),
                hit("COURSE_METADATA", courseA, contentA, null, 0.7, "a3"),
                hit("COURSE_METADATA", courseB, contentB, null, 0.6, "b1")));
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of(
                // The vector scores stay inside the relevance window of 0.06.
                hit("COURSE_METADATA", courseB, contentB, null, 0.9, "b1"),
                hit("COURSE_METADATA", courseC, contentC, null, 0.88, "c1"),
                hit("COURSE_METADATA", courseA, contentA, null, 0.86, "a1")));

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactly(courseB, courseA, courseC);
    }

    @Test
    void aCourseThatWentOfflineIsRecalledAgainInsteadOfFilteringTheOldResult() {
        var fixture = fixture();
        fixture.courses.offlineAt = 2;

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.projection.queries).hasSize(8);
        assertThat(fixture.model.calls).isEqualTo(1);
    }

    @Test
    void anUnstableResultFailsAfterOneNewRecallWithTheSameQueryVector() {
        var fixture = fixture();
        fixture.courses.changeCurrentVersion = true;

        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThat(fixture.projection.queries).hasSize(8);
        assertThat(fixture.model.calls).isEqualTo(1);
    }

    @Test
    void aGenerationChangeBetweenRecallAndRecheckEmbedsAgainForTheNewGeneration() {
        var next = new IndexGeneration("gnext", "model-next", 3, "rag-chunks-gtest-gnext", "ACTIVE");
        // The generation rolls over at the moment the first recheck finds course A offline.
        var active = new java.util.concurrent.atomic.AtomicReference<>(GENERATION);
        var fixture = fixture(scopes -> { }, active::get);
        fixture.courses.offlineAt = 2;
        fixture.courses.onOffline = () -> active.set(next);

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.model.lastRequest.model()).isEqualTo("model-next");
    }

    @Test
    void pagesOfAQueryNeverRepeatACourse() {
        UUID[] courses = {courseA, courseB};
        var fixture = fixture();
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> java.util.stream.IntStream.range(0, 2)
                .mapToObj(index -> hit("COURSE_METADATA", courses[index], index == 0 ? contentA : contentB, null,
                        1.0 - index, "chunk-" + index)).toList());

        var seen = new HashSet<UUID>();
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        first.items().forEach(course -> assertThat(seen.add(course.courseId())).isTrue());
        int pages = 1;
        boolean hasNext = first.hasNext();
        while (hasNext) {
            var page = fixture.service.publicSearch(null, null, "图", pages + 1, 1);
            page.items().forEach(course -> assertThat(seen.add(course.courseId())).isTrue());
            pages++;
            hasNext = page.hasNext();
        }

        assertThat(seen).containsExactlyInAnyOrder(courseA, courseB);
        assertThat(pages).isEqualTo(2);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(4);
    }

    @Test
    void firstSearchCanReadALaterPageWithoutWideningRecall() {
        UUID courseC = UUID.randomUUID();
        UUID contentC = UUID.randomUUID();
        var fixture = threeCourses(courseC, contentC);
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseA, contentA, null, 0.9, "a"),
                hit("COURSE_METADATA", courseB, contentB, null, 0.8, "b"),
                hit("COURSE_METADATA", courseC, contentC, null, 0.7, "c")));
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of());

        var page = fixture.service.publicSearch(null, null, "图", 2, 1);

        assertThat(page.items()).hasSize(1);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.hasNext()).isTrue();
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(4);
        var firstPage = fixture.service.publicSearch(null, null, "图", 1, 1);
        var lastPage = fixture.service.publicSearch(null, null, "图", 3, 1);
        assertThat(firstPage.items()).hasSize(1);
        assertThat(lastPage.items()).hasSize(1);
        assertThat(lastPage.hasNext()).isFalse();
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(4);
    }

    @Test
    void sameScopeSnapshotIsSharedWithoutAnotherEmbeddingOrRecall() {
        var fixture = fixture();
        var first = fixture.service.publicSearch(null, List.of(TAG_ONE, TAG_TWO, TAG_ONE), "  图   像 ", 1, 10);
        int queries = fixture.projection.queries.size();
        // No user id enters the fingerprint; the same visible scope shares one snapshot.
        var second = fixture.service.publicSearch(null, List.of(TAG_TWO, TAG_ONE), "图 像", 1, 10);

        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrderElementsOf(first.items().stream()
                        .map(SearchDtos.PublicCourse::courseId).toList());
        assertThat(second.indexVersion()).isEqualTo(first.indexVersion());
        assertThat(fixture.snapshots.records()).isEqualTo(1);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(queries);
    }

    @Test
    void anonymousAndSessionScopesDoNotShareASnapshot() {
        var fixture = fixture();
        var anonymous = fixture.service.publicSearch(null, null, "图", 1, 10);
        var session = fixture.service.sessionSearch(null, null, "图", 1, 10);

        assertThat(anonymous.items()).isNotEmpty();
        assertThat(session.items()).isNotEmpty();
        assertThat(fixture.snapshots.records()).isEqualTo(2);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void anExpiredSnapshotRebuildsTheRequestedPageWithTheNewRanking() {
        var fixture = fixture();
        ranked(fixture, courseA, contentA, "a", courseB, contentB, "b");
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);
        fixture.snapshots.expireAll();
        // The rebuild reads the current catalog, so the new page two differs from the expired one.
        ranked(fixture, courseB, contentB, "b", courseA, contentA, "a");

        var second = fixture.service.publicSearch(null, null, "图", 2, 1);

        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.projection.queries).hasSize(8);
        var refreshedFirst = fixture.service.publicSearch(null, null, "图", 1, 1);
        var refreshedSecond = fixture.service.publicSearch(null, null, "图", 2, 1);

        assertThat(refreshedFirst.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(refreshedSecond.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.projection.queries).hasSize(8);
    }

    @Test
    void anExpiredSnapshotWithTheSameIndexVersionKeepsTheRequestedPage() {
        var fixture = fixture();
        ranked(fixture, courseA, contentA, "a", courseB, contentB, "b");
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);

        fixture.snapshots.expireAll();
        var second = fixture.service.publicSearch(null, null, "图", 2, 1, first.indexVersion());

        assertThat(second.page()).isEqualTo(2);
        assertThat(second.indexVersion()).isEqualTo(first.indexVersion());
        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void redisFailureIsUnavailableWithoutFallingBackToANewSearch() {
        var fixture = fixture();
        fixture.snapshots.fail();

        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThat(fixture.model.calls).isZero();
        assertThat(fixture.projection.queries).isEmpty();
    }

    @Test
    void aSameVersionCourseTakedownInvalidatesTheExactSnapshotAndRebuildsOnce() {
        var fixture = fixture();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        fixture.courses.takeOffline(courseA);

        var rebuilt = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(rebuilt.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.snapshots.invalidations()).isEqualTo(1);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.projection.queries).hasSize(8);
    }

    @Test
    void aPageInvalidatedWhileTheIndexMovesRebuildsEvenWhenItsRecordWasEvicted() {
        var fixture = fixture();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        fixture.courses.takeOffline(courseA);
        int invalidatedCheck = fixture.courses.projectionCalls + 1;
        fixture.courses.onProjection = calls -> {
            if (calls == invalidatedCheck) {
                // Another request evicts the record while the index revision moves during the recheck.
                fixture.revision.incrementAndGet();
                fixture.snapshots.expireAll();
            }
        };

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.projection.queries).hasSize(8);
    }

    @Test
    void aFirstSearchInvalidatesAnUnusableCachedPageAndBuildsOnceMore() {
        var fixture = fixture();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        fixture.courses.takeOffline(courseA);

        var second = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.snapshots.invalidations()).isEqualTo(1);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void aPageOutsideTheSnapshotIsAnInvalidRequest() {
        var fixture = fixture();
        fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 3, 10))
                .isInstanceOf(SearchExceptions.InvalidSearchRequest.class);
    }

    @Test
    void aZeroHitSnapshotOnlyServesTheFirstPage() {
        var fixture = fixture();
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of());

        var first = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(first.items()).isEmpty();
        assertThat(first.total()).isZero();
        assertThat(first.hasNext()).isFalse();
        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 2, 10))
                .isInstanceOf(SearchExceptions.InvalidSearchRequest.class);
    }

    @Test
    void anIndexRevisionChangeRebuildsTheSameScopeInsteadOfServingTheOldRanking() {
        var fixture = fixture();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        fixture.revision.incrementAndGet();

        var refreshed = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(refreshed.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.projection.queries).hasSize(8);
    }

    @Test
    void repeatedReadsAfterAnIndexUpdateKeepOneFreshSnapshot() {
        var fixture = fixture();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        fixture.revision.incrementAndGet();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        fixture.revision.incrementAndGet();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        assertThat(fixture.model.calls).isEqualTo(3);
        int queries = fixture.projection.queries.size();

        var fromFirst = fixture.service.publicSearch(null, null, "图", 1, 10);
        var fromSecond = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(fromFirst).isEqualTo(fromSecond);
        assertThat(fixture.snapshots.records()).isEqualTo(1);
        assertThat(fixture.model.calls).isEqualTo(3);
        assertThat(fixture.projection.queries).hasSize(queries);
    }

    @Test
    void aRevisionChangeBetweenPagesReadsTheNewRankingOrder() {
        var fixture = fixture();
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseA, contentA, null, 0.9, "a"),
                hit("COURSE_METADATA", courseB, contentB, null, 0.8, "b")));
        var first = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(first.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);

        // The same generation publishes a new revision with the opposite rank order.
        fixture.revision.incrementAndGet();
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseB, contentB, null, 0.9, "b"),
                hit("COURSE_METADATA", courseA, contentA, null, 0.8, "a")));

        var second = fixture.service.publicSearch(null, null, "图", 2, 1);
        var refreshedFirst = fixture.service.publicSearch(null, null, "图", 1, 1);

        // The old page two would have returned B; the new snapshot order puts A there instead.
        assertThat(second.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseA);
        assertThat(refreshedFirst.items()).extracting(SearchDtos.PublicCourse::courseId).containsExactly(courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.projection.queries).hasSize(8);
    }

    @Test
    void aGenerationChangeRebuildsTheSnapshotForTheNewGeneration() {
        var active = new java.util.concurrent.atomic.AtomicReference<>(GENERATION);
        var fixture = fixture(scopes -> { }, active::get);
        fixture.service.publicSearch(null, null, "图", 1, 10);
        active.set(new IndexGeneration("gnext", "model-next", 3, "rag-chunks-gtest-gnext", "ACTIVE"));

        var refreshed = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(refreshed.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.model.calls).isEqualTo(2);
        assertThat(fixture.model.lastRequest.model()).isEqualTo("model-next");
    }

    @Test
    void aRevisionChangeDuringBuildIsRetriedOnceWithTheSameGeneration() {
        var fixture = fixture();
        fixture.courses.onProjection = calls -> {
            if (calls == 1) {
                fixture.revision.incrementAndGet();
            }
        };

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.items()).extracting(SearchDtos.PublicCourse::courseId)
                .containsExactlyInAnyOrder(courseA, courseB);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(8);
    }

    @Test
    void aRevisionThatKeepsChangingDuringBuildFailsClosed() {
        var fixture = fixture();
        fixture.courses.onProjection = calls -> fixture.revision.incrementAndGet();

        assertThatThrownBy(() -> fixture.service.publicSearch(null, null, "图", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(8);
    }

    @Test
    void aRevisionChangeDuringPageVerificationRetriesWithTheCurrentIndex() {
        var fixture = fixture();
        fixture.service.publicSearch(null, null, "图", 1, 10);
        int nextCheck = fixture.courses.projectionCalls + 1;
        fixture.courses.onProjection = calls -> {
            if (calls == nextCheck) {
                fixture.revision.incrementAndGet();
            }
        };

        fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void aPageRecheckVerifiesOnlyTheRequestedPage() {
        UUID courseC = UUID.randomUUID();
        UUID contentC = UUID.randomUUID();
        var fixture = threeCourses(courseC, contentC);
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", courseA, contentA, null, 0.9, "a"),
                hit("COURSE_METADATA", courseB, contentB, null, 0.8, "b"),
                hit("COURSE_METADATA", courseC, contentC, null, 0.7, "c")));
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of());
        fixture.service.publicSearch(null, null, "图", 1, 1);
        int queries = fixture.projection.queries.size();
        fixture.courses.projectionCourseIds.clear();

        var second = fixture.service.publicSearch(null, null, "图", 2, 1);

        assertThat(second.items()).hasSize(1);
        assertThat(fixture.courses.projectionCourseIds.getLast())
                .containsExactly(second.items().getFirst().courseId());
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(queries);
    }

    @Test
    void aHiddenMaterialInvalidatesTheExactSnapshotAndRebuildsOnce() {
        var fixture = fixture();
        fixture.projection.materialOnly = true;
        var first = fixture.service.sessionSearch(null, null, "资料", 1, 10);
        assertThat(first.items()).isNotEmpty();
        fixture.materials.afterRecall = List.of();

        var rebuilt = fixture.service.sessionSearch(null, null, "资料", 1, 10);

        assertThat(rebuilt.items()).isEmpty();
        assertThat(fixture.snapshots.invalidations()).isEqualTo(1);
        assertThat(fixture.model.calls).isEqualTo(2);
    }

    @Test
    void snapshotKeepsAtMostOneHundredDeduplicatedAndTrimmedCards() {
        List<CoursePorts.ActiveCourse> many = new ArrayList<>();
        for (int index = 0; index < 120; index++) {
            many.add(active(UUID.randomUUID(), UUID.randomUUID(), 1, TAG_ONE, NOW.plusSeconds(index)));
        }
        var fixture = fixture(many, scopes -> { }, () -> GENERATION);
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> many.stream()
                .map(course -> hit("COURSE_METADATA", course.courseId(), course.contentId(), null, 0.9,
                        "chunk-" + course.courseId())).toList());
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of());

        var page = fixture.service.publicSearch(null, null, "图", 1, 10);

        assertThat(page.total()).isEqualTo(100);
        assertThat(page.hasNext()).isTrue();
        assertThat(fixture.snapshots.cached()).hasSize(100);
        assertThat(fixture.snapshots.cached()).allSatisfy(candidate -> {
            assertThat(candidate.course().name()).isNotBlank();
            assertThat(candidate.evidence().body().codePointCount(0, candidate.evidence().body().length()))
                    .isLessThanOrEqualTo(101);
        });
    }

    private void assertStaleMaterialRejected(UUID version, long epoch) {
        var fixture = fixture();
        fixture.projection.materialOnly = true;
        fixture.materials.afterRecall = List.of(new MaterialPorts.ActiveMaterial(material, version, 1,
                epoch, "sha256:file", "讲义"));
        assertThatThrownBy(() -> fixture.service.sessionSearch(null, null, "资料", 1, 10))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        // The second attempt reads the material path again and stops at the uncovered material.
        assertThat(fixture.materials.calls).isEqualTo(3);
    }

    private static final IndexGeneration GENERATION = new IndexGeneration("gtest", "model", 3,
            "rag-chunks-gtest-gtest", "ACTIVE");

    private static void ranked(Fixture fixture, UUID firstCourse, UUID firstContent, String firstId,
            UUID secondCourse, UUID secondContent, String secondId) {
        fixture.projection.legs.put("COURSE_METADATA bm25", limit -> List.of(
                hit("COURSE_METADATA", firstCourse, firstContent, null, 0.9, firstId),
                hit("COURSE_METADATA", secondCourse, secondContent, null, 0.8, secondId)));
        fixture.projection.legs.put("COURSE_OUTLINE bm25", limit -> List.of());
        fixture.projection.legs.put("COURSE_METADATA knn", limit -> List.of());
    }

    private Fixture fixture() {
        return fixture(scopes -> { }, () -> GENERATION);
    }

    private Fixture threeCourses(UUID courseC, UUID contentC) {
        return fixture(List.of(active(courseA, contentA, 1, TAG_ONE, NOW),
                active(courseB, contentB, 1, TAG_TWO, NOW), active(courseC, contentC, 1, TAG_ONE, NOW)),
                scopes -> { }, () -> GENERATION);
    }

    private Fixture fixture(java.util.function.Consumer<Map<UUID, List<ScopedCandidate>>> scopes) {
        return fixture(scopes, () -> GENERATION);
    }

    private Fixture fixture(java.util.function.Consumer<Map<UUID, List<ScopedCandidate>>> change,
            java.util.function.Supplier<IndexGeneration> generation) {
        return fixture(List.of(active(courseA, contentA, 1, TAG_ONE, NOW.plusSeconds(20)),
                active(courseB, contentB, 1, TAG_TWO, NOW.plusSeconds(10))), change, generation);
    }

    private Fixture fixture(List<CoursePorts.ActiveCourse> active,
            java.util.function.Consumer<Map<UUID, List<ScopedCandidate>>> change,
            java.util.function.Supplier<IndexGeneration> generation) {
        var revision = new AtomicLong();
        var courses = new FakeCourses(active);
        var materials = new FakeMaterials(List.of(new MaterialPorts.ActiveMaterial(material, materialVersion, 1,
                1, "sha256:file", "讲义")));
        var projection = new FakeProjection(ids);
        // The second candidate in each list is verified but not yet published by the business slice.
        Map<UUID, List<ScopedCandidate>> known = new HashMap<>();
        for (var course : active) {
            known.put(course.courseId(), course.contentId().equals(contentA)
                    ? List.of(scope(course.contentId(), 1, 1, "scope-a"),
                            scope(UUID.randomUUID(), 2, 2, "scope-a-pending"))
                    : List.of(scope(course.contentId(), 1, 1, "scope-b")));
        }
        known.put(material, List.of(scope(materialVersion, 1, 1, "scope-m"),
                scope(UUID.randomUUID(), 2, 2, "scope-m-pending")));
        change.accept(known);
        var scopes = new FakeScopes(known, () -> generation.get().generation());
        var model = new FakeModel();
        var embedding = new EmbeddingService(model, new FakeAdmission(NOW), new FakeRepository(NOW),
                new EmbeddingSettings("dashscope", "pending-model", 4, 1000, "rag-chunks-gtest-", "pending",
                        "rag-chunks-gtest-pending"),
                Clock.fixed(NOW, ZoneOffset.UTC));
        var snapshots = new FakeSnapshotStore();
        var service = new CourseSearchService(courses, materials, embedding, projection, scopes,
                (GenerationReader) () -> java.util.Optional.of(generation.get()), snapshots, revision::get);
        return new Fixture(service, courses, materials, projection, model, snapshots, revision);
    }

    private CoursePorts.ActiveCourse active(UUID courseId, UUID contentId, long epoch, UUID tag,
            Instant firstPublishedAt) {
        return new CoursePorts.ActiveCourse(courseId, contentId, epoch, firstPublishedAt, CATEGORY, List.of(tag));
    }

    private record Fixture(CourseSearchService service, FakeCourses courses, FakeMaterials materials,
            FakeProjection projection, FakeModel model, FakeSnapshotStore snapshots, AtomicLong revision) { }

    private final class FakeCourses extends SearchTestDoubles.FakeCourses {
        private FakeCourses(List<CoursePorts.ActiveCourse> active) {
            super(active, ids);
        }
    }
}
