package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RecentCoursesTest {
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T04:00:00Z");

    private final LearningRepository repository = mock(LearningRepository.class);
    private final LearningPorts.CourseRecordTitles courseTitles = mock(LearningPorts.CourseRecordTitles.class);
    private final LearningPorts.MaterialRecordTitles materialTitles = mock(LearningPorts.MaterialRecordTitles.class);
    private final RecentCourses recentCourses = new RecentCourses(repository, courseTitles, materialTitles);

    @BeforeEach
    void emptyFacts() {
        when(repository.recentLearningFacts(any(), anyCollection(), any(), any(), any())).thenReturn(List.of());
        when(repository.recentCourseMaterialFacts(any(), anyCollection(), any(), any(), any())).thenReturn(List.of());
    }

    @Test
    void emptyHistoryReturnsNoItemsWithoutTitleProviders() {
        when(repository.recentCourseCandidates(eq(ACCOUNT), any(), any(), any(), anyInt())).thenReturn(List.of());

        assertThat(recentCourses.read(ACCOUNT, NOW).items()).isEmpty();
        verifyNoInteractions(courseTitles, materialTitles);
    }

    @Test
    void returnsFourRecentVisibleCoursesAndBatchesOnlySelectedFacts() {
        List<LearningRepository.RecentCourseCandidate> candidates = new ArrayList<>();
        for (int index = 0; index < 6; index++) {
            candidates.add(new LearningRepository.RecentCourseCandidate(
                    UUID.fromString("00000000-0000-4000-8000-00000000010" + index),
                    NOW.minusSeconds(100 - index)));
        }
        List<LearningRepository.RecentCourseCandidate> ordered = candidates.stream()
                .sorted(Comparator.comparing(LearningRepository.RecentCourseCandidate::lastAt).reversed()
                        .thenComparing(candidate -> candidate.courseId().toString())).toList();
        UUID hidden = ordered.getFirst().courseId();
        List<UUID> visible = ordered.subList(1, 5).stream()
                .map(LearningRepository.RecentCourseCandidate::courseId).toList();
        stubCandidates(ordered);
        Map<UUID, String> courses = new LinkedHashMap<>();
        Map<LearningPorts.SectionKey, String> sections = new LinkedHashMap<>();
        List<Object[]> learningRows = new ArrayList<>();
        for (LearningRepository.RecentCourseCandidate candidate : ordered) {
            UUID courseId = candidate.courseId();
            UUID sectionId = UUID.nameUUIDFromBytes(courseId.toString().getBytes());
            if (!courseId.equals(hidden)) {
                courses.put(courseId, "Course " + courseId);
                sections.put(new LearningPorts.SectionKey(courseId, sectionId), "Section " + courseId);
            }
            learningRows.add(new Object[] {courseId, sectionId, candidate.lastAt()});
        }
        when(courseTitles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList()))
                .thenAnswer(invocation -> new LearningPorts.CourseTitles(courses, sections));
        when(repository.recentLearningFacts(eq(ACCOUNT), anyCollection(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Collection<UUID> ids = invocation.getArgument(1);
                    return learningRows.stream().filter(row -> ids.contains((UUID) row[0])).toList();
                });

        var result = recentCourses.read(ACCOUNT, NOW).items();

        assertThat(result).extracting(LearningViews.RecentCourse::courseId).containsExactlyElementsOf(visible);
        assertThat(result).extracting(LearningViews.RecentCourse::visitedAt).isSortedAccordingTo(
                Comparator.reverseOrder());
        verify(repository).recentLearningFacts(eq(ACCOUNT), eq(visible), any(), any(), any());
        verify(repository, never()).recentLearningFacts(eq(ACCOUNT), eq(List.of(hidden)), any(), any(), any());
        verify(repository, never()).recentLearningFacts(eq(ACCOUNT),
                eq(List.of(ordered.getLast().courseId())), any(), any(), any());
    }

    @Test
    void materialResumeSectionDoesNotCountAsAVisitedSectionAndUsesCurrentCover() {
        UUID course = UUID.randomUUID();
        UUID actualSection = UUID.randomUUID();
        UUID materialSection = UUID.randomUUID();
        UUID hiddenSection = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID hiddenMaterial = UUID.randomUUID();
        stubCandidates(List.of(new LearningRepository.RecentCourseCandidate(course, NOW.minusSeconds(30))));
        when(repository.recentLearningFacts(eq(ACCOUNT), anyCollection(), any(), any(), any())).thenReturn(List.of(
                new Object[] {course, actualSection, NOW.minusSeconds(300)},
                new Object[] {course, hiddenSection, NOW.minusSeconds(10)}));
        when(repository.recentCourseMaterialFacts(eq(ACCOUNT), anyCollection(), any(), any(), any())).thenReturn(
                List.of(new Object[] {course, material, materialSection, NOW.minusSeconds(60)},
                        new Object[] {course, hiddenMaterial, actualSection, NOW.minusSeconds(1)}));
        Map<LearningPorts.SectionKey, String> sections = Map.of(
                new LearningPorts.SectionKey(course, actualSection), "Actual section",
                new LearningPorts.SectionKey(course, materialSection), "Material section");
        Map<UUID, String> covers = Map.of(course, "/api/v1/public/course-covers/" + course);
        when(courseTitles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList())).thenReturn(
                new LearningPorts.CourseTitles(Map.of(course, "Current course"), sections, covers));
        when(materialTitles.readCurrentTitles(eq(ACCOUNT), anyList()))
                .thenReturn(Map.of(material, "Current material"));

        var courseView = recentCourses.read(ACCOUNT, NOW).items().getFirst();

        assertThat(courseView.title()).isEqualTo("Current course");
        assertThat(courseView.cover()).isEqualTo("/api/v1/public/course-covers/" + course);
        assertThat(courseView.visitedSectionIds()).containsExactly(actualSection);
        assertThat(courseView.resumeSection().sectionId()).isEqualTo(materialSection);
        assertThat(courseView.resumeSection().title()).isEqualTo("Material section");
        assertThat(courseView.resumeSection().visitedAt()).isEqualTo(NOW.minusSeconds(60));
        // A hidden section visit is omitted while its visible course still falls back to the catalog time.
        assertThat(courseView.visitedAt()).isEqualTo(NOW.minusSeconds(10));
    }

    @Test
    void hiddenCourseAndHiddenMaterialOnlyGroupsAreOmitted() {
        UUID visibleCourse = UUID.randomUUID();
        UUID hiddenCourse = UUID.randomUUID();
        UUID hiddenMaterial = UUID.randomUUID();
        stubCandidates(List.of(
                new LearningRepository.RecentCourseCandidate(visibleCourse, NOW.minusSeconds(10)),
                new LearningRepository.RecentCourseCandidate(hiddenCourse, NOW.minusSeconds(20))));
        when(repository.recentCourseMaterialFacts(eq(ACCOUNT), anyCollection(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Collection<UUID> ids = invocation.getArgument(1);
                    return ids.contains(visibleCourse)
                            ? List.<Object[]>of(new Object[] {visibleCourse, hiddenMaterial, null, NOW.minusSeconds(5)})
                            : List.of();
                });
        when(courseTitles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList())).thenReturn(
                new LearningPorts.CourseTitles(Map.of(visibleCourse, "Visible"), Map.of()));
        when(materialTitles.readCurrentTitles(eq(ACCOUNT), anyList())).thenReturn(Map.of());

        assertThat(recentCourses.read(ACCOUNT, NOW).items()).isEmpty();
        verify(materialTitles).readCurrentTitles(ACCOUNT, List.of(hiddenMaterial));
    }

    @Test
    void titleDependencyFailureIsUnavailableInsteadOfEmptyHistory() {
        UUID course = UUID.randomUUID();
        when(repository.recentCourseCandidates(eq(ACCOUNT), any(), any(), any(), anyInt()))
                .thenReturn(List.of(new LearningRepository.RecentCourseCandidate(course, NOW)));
        when(courseTitles.readCurrentTitles(ACCOUNT, List.of(course), List.of()))
                .thenThrow(new IllegalStateException("Unavailable"));

        assertThatThrownBy(() -> recentCourses.read(ACCOUNT, NOW))
                .isInstanceOfSatisfying(LearningFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        verifyNoInteractions(materialTitles);
    }

    private void stubCandidates(List<LearningRepository.RecentCourseCandidate> candidates) {
        when(repository.recentCourseCandidates(eq(ACCOUNT), any(), any(), any(), anyInt()))
                .thenAnswer(invocation -> {
                    Instant afterAt = invocation.getArgument(2);
                    UUID afterId = invocation.getArgument(3);
                    int limit = invocation.getArgument(4);
                    return candidates.stream()
                            .filter(candidate -> afterAt == null || candidate.lastAt().isBefore(afterAt)
                                    || candidate.lastAt().equals(afterAt)
                                            && candidate.courseId().toString().compareTo(afterId.toString()) > 0)
                            .sorted(Comparator.comparing(LearningRepository.RecentCourseCandidate::lastAt)
                                    .reversed().thenComparing(candidate -> candidate.courseId().toString()))
                            .limit(limit).toList();
                });
    }
}
