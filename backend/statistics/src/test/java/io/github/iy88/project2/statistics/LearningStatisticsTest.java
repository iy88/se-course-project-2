package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class LearningStatisticsTest {
    private final LearningRepository repository = mock(LearningRepository.class);
    private final LearningStatistics statistics = new LearningStatistics(repository);
    private final Instant from = Instant.parse("2026-12-01T00:00:00Z");
    private final Instant to = Instant.parse("2026-12-08T00:00:00Z");

    @Test
    void readsWindowTotalsWithoutObjectDimension() {
        when(repository.activeStudents(any(), any())).thenReturn(5L);
        when(repository.courseVisitsInPeriod(any(), any())).thenReturn(11L);
        when(repository.sectionVisitsInPeriod(any(), any())).thenReturn(12L);
        when(repository.materialVisitsInPeriod(any(), any())).thenReturn(13L);

        var aggregates = statistics.read(null, null, from, to);

        assertThat(aggregates.object()).isNull();
        assertThat(aggregates.activeStudents()).isEqualTo(5);
        assertThat(aggregates.courseVisits()).isEqualTo(11);
        assertThat(aggregates.sectionVisits()).isEqualTo(12);
        assertThat(aggregates.materialVisits()).isEqualTo(13);
    }

    @Test
    void readsCourseDimension() {
        UUID course = UUID.randomUUID();
        when(repository.courseStudentCount(course)).thenReturn(3L);
        when(repository.courseVisits(course, from, to)).thenReturn(7L);

        var object = statistics.read("course", course, from, to).object();

        assertThat(object.objectType()).isEqualTo("course");
        assertThat(object.studentsTotal()).isEqualTo(3);
        assertThat(object.visitsInPeriod()).isEqualTo(7);
    }

    @Test
    void readsSectionAndMaterialDimensions() {
        UUID section = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        when(repository.sectionStudentCount(section)).thenReturn(2L);
        when(repository.sectionVisits(section, from, to)).thenReturn(4L);
        when(repository.materialStudentCount(material)).thenReturn(6L);
        when(repository.materialVisits(material, from, to)).thenReturn(9L);

        assertThat(statistics.read("section", section, from, to).object().studentsTotal()).isEqualTo(2);
        assertThat(statistics.read("material", material, from, to).object().visitsInPeriod()).isEqualTo(9);
    }

    @Test
    void rejectsUnknownDimension() {
        assertThatThrownBy(() -> statistics.read("unknown", UUID.randomUUID(), from, to))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }
}
