package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class CourseStudentCountsTest {
    private final LearningRepository repository = mock(LearningRepository.class);
    private final CourseStudentCounts counts = new CourseStudentCounts(repository,
            LearningVisitsTest.provider(null));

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
        assertThatThrownBy(() -> counts.courseCount(UUID.randomUUID()))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(503));
    }

    @Test
    void sectionCountsReportConfirmedVisits() {
        UUID section = UUID.randomUUID();
        when(repository.sectionStudentCounts(java.util.Set.of(section))).thenReturn(Map.of(section, 2L));

        LearningViews.SectionStudentCounts result = counts.sectionCounts(List.of(section));

        assertThat(result.items()).containsExactly(new LearningViews.SectionCount(section, 2L));
        assertThat(result.asOf()).isBefore(Instant.now().plusSeconds(1));
    }
}
