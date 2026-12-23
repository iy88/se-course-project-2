package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class CourseStudentCountsTest {
    private final LearningRepository repository = mock(LearningRepository.class);
    private final CoursePorts courses = mock(CoursePorts.class);
    private final LearningPorts.PublishedSections sections = mock(LearningPorts.PublishedSections.class);
    private final CourseStudentCounts counts = new CourseStudentCounts(repository, courses, sections);

    @Test
    void batchCountsKeepRequestedOrderAndZeroForUnvisitedCourses() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(repository.courseStudentCounts(java.util.Set.of(first, second))).thenReturn(Map.of(first, 4L));

        LearningPorts.Counts result = counts.getCourseCounts(List.of(second, first));

        assertThat(result.items()).containsExactly(new LearningPorts.Count(second, 0L),
                new LearningPorts.Count(first, 4L));
    }

    @Test
    void courseCountRequiresPublishedCourse() {
        UUID course = UUID.randomUUID();
        when(courses.activeProjection(List.of(course), List.of())).thenReturn(
                new CoursePorts.ActiveProjection(List.of(), List.of(), List.of(), List.of()));
        assertThatThrownBy(() -> counts.courseCount(course))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));

        when(courses.activeProjection(List.of(course), List.of())).thenReturn(
                new CoursePorts.ActiveProjection(List.of(new CoursePorts.ActiveCourse(course, UUID.randomUUID(), 1L,
                        Instant.now(), null, List.of())), List.of(), List.of(), List.of()));
        when(repository.courseStudentCount(course)).thenReturn(3L);
        assertThat(counts.courseCount(course).items()).containsExactly(
                new LearningViews.CourseStudentCount(course, 3L));
    }

    @Test
    void sectionCountsReportConfirmedVisits() {
        UUID section = UUID.randomUUID();
        when(repository.sectionStudentCounts(java.util.Set.of(section))).thenReturn(Map.of(section, 2L));

        LearningViews.SectionStudentCounts result = counts.sectionCounts(List.of(section));

        assertThat(result.items()).containsExactly(new LearningViews.SectionCount(section, 2L));
        assertThat(result.asOf()).isBefore(Instant.now().plusSeconds(1));
    }

    @Test
    void sectionCountRequiresCurrentPublishedSection() {
        UUID section = UUID.randomUUID();
        assertThatThrownBy(() -> counts.sectionCount(section))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        verifyNoInteractions(repository);

        when(sections.isPublished(section)).thenReturn(true);
        assertThat(counts.sectionCount(section).studentVisits()).isZero();
        when(repository.sectionStudentCount(section)).thenReturn(2L);
        assertThat(counts.sectionCount(section).studentVisits()).isEqualTo(2);
    }
}
