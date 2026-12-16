package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchProjection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CourseRecallTest {

    @Test
    void scopeCohortsStayDisjointAndStableBeyondTheTermsLimit() {
        List<String> scopes = IntStream.range(0, CourseRecall.MAX_SCOPE_TERMS + 1)
                .mapToObj(index -> "scope-" + index).toList();
        List<String> reversed = new ArrayList<>(scopes);
        Collections.reverse(reversed);

        List<List<String>> cohorts = CourseRecall.scopeCohorts(scopes);

        assertThat(CourseRecall.scopeCohorts(reversed)).isEqualTo(cohorts);
        assertThat(cohorts).hasSize(2);
        assertThat(cohorts).allSatisfy(cohort ->
                assertThat(cohort.size()).isBetween(1, CourseRecall.MAX_SCOPE_TERMS));
        assertThat(cohorts.getFirst()).hasSize(CourseRecall.MAX_SCOPE_TERMS);
        Set<String> union = cohorts.stream().flatMap(List::stream).collect(Collectors.toSet());
        assertThat(union).isEqualTo(Set.copyOf(scopes));
        assertThat(Collections.disjoint(cohorts.get(0), cohorts.get(1))).isTrue();
    }

    @Test
    void readCohortsUsesTheSameStepAndMergesBeforeProjection() {
        List<Integer> steps = new ArrayList<>();
        CourseRecall.LegRead page = CourseRecall.readCohorts(
                List.of(List.of("a"), List.of("b")), 3, (step, cohort) -> {
                    steps.add(step);
                    return "a".equals(cohort.getFirst())
                            ? List.of(hit("a1", 0.7), hit("a2", 0.9))
                            : List.of(hit("b1", 0.8));
                });

        assertThat(steps).containsExactly(3, 3);
        assertThat(page.hits()).extracting(SearchProjection.Hit::documentId)
                .containsExactly("a2", "b1", "a1");
        assertThat(page.exhausted()).isTrue();
    }

    @Test
    void readCohortsKeepsOnlyTheGlobalTopStepWhenACohortIsFull() {
        CourseRecall.LegRead page = CourseRecall.readCohorts(
                List.of(List.of("a"), List.of("b")), 2, (step, cohort) ->
                        "a".equals(cohort.getFirst())
                                ? List.of(hit("a1", 0.7), hit("a2", 0.9))
                                : List.of(hit("b1", 0.8)));

        assertThat(page.hits()).extracting(SearchProjection.Hit::documentId)
                .containsExactly("a2", "b1");
        assertThat(page.exhausted()).isFalse();
    }

    @Test
    void shortCohortsDoNotProveExhaustionWhenTheMergeDropsHits() {
        var page = CourseRecall.readCohorts(List.of(List.of("a"), List.of("b")), 3, (step, cohort) ->
                List.of(hit(cohort.getFirst(), 0.8), hit(cohort.getFirst() + "2", 0.7)));
        assertThat(page.hits()).hasSize(3);
        assertThat(page.exhausted()).isFalse();
    }

    @Test
    void aFailedCohortIsNotSwallowed() {
        SearchFailure failure = new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "synthetic");

        assertThatThrownBy(() -> CourseRecall.readCohorts(List.of(List.of("a"), List.of("b")), 200,
                (step, cohort) -> {
                    if ("b".equals(cohort.getFirst())) {
                        throw failure;
                    }
                    return List.of(hit("a1", 1.0));
                })).isSameAs(failure);
    }

    @Test
    void aFullScanWindowThatCannotProveExhaustionFailsClosed() {
        List<Integer> steps = new ArrayList<>();

        assertThatThrownBy(() -> CourseRecall.leg(List.of(List.of("scope")), (step, cohort) -> {
            steps.add(step);
            return Collections.nCopies(step, hit("same-" + step, 1.0));
        }, hits -> List.of(candidate())))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThat(steps).containsExactly(200, 400, 800);
    }

    @Test
    void aShortPageKeepsTheFewDistinctCourses() {
        List<PathCandidate> candidates = List.of(candidate(UUID.randomUUID()), candidate(UUID.randomUUID()));
        List<Integer> steps = new ArrayList<>();

        List<PathCandidate> result = CourseRecall.leg(List.of(List.of("scope")), (step, cohort) -> {
            steps.add(step);
            return List.of(hit("a", 1.0), hit("a", 0.9));
        }, hits -> candidates);

        assertThat(result).isEqualTo(candidates);
        assertThat(steps).containsExactly(200);
    }

    private static SearchProjection.Hit hit(String documentId, double score) {
        return new SearchProjection.Hit(documentId, documentId, "COURSE_OUTLINE", null, null, null, null, null,
                "title", "body", "", "SOURCE", "locator", score);
    }

    private static PathCandidate candidate() {
        return candidate(UUID.randomUUID());
    }

    private static PathCandidate candidate(UUID courseId) {
        return new PathCandidate(courseId, UUID.randomUUID(), null, null, null, 0, "COURSE_OUTLINE",
                "title", "body", null, 0);
    }
}
