package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class LearningStatisticsTest {
    private final LearningRepository repository = mock(LearningRepository.class);
    private final LearningStatistics statistics = new LearningStatistics(repository);
    private final Instant from = Instant.parse("2026-12-01T00:00:00Z");
    private final Instant to = Instant.parse("2026-12-03T00:00:00Z");

    @Test
    void fillsZeroBucketsAndPlacesCountsOnTheirUtcDay() {
        when(repository.dailyLearning(from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)), 3L, 5L, 2L}));
        when(repository.dailyMaterialVisits(from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 2)), 4L}));
        when(repository.activeStudents(from, to)).thenReturn(3L);
        when(repository.courseVisitsInPeriod(from, to)).thenReturn(5L);
        when(repository.sectionVisitsInPeriod(from, to)).thenReturn(2L);
        when(repository.materialVisitsInPeriod(from, to)).thenReturn(4L);

        var view = statistics.overview(from, to);

        assertThat(view.daily()).hasSize(2);
        assertThat(view.daily().getFirst().activeStudents()).isEqualTo(3);
        assertThat(view.daily().getFirst().materialVisits()).isZero();
        assertThat(view.daily().getLast().materialVisits()).isEqualTo(4);
        assertThat(view.daily().getLast().courseVisits()).isZero();
        assertThat(view.activeStudents()).isEqualTo(3);
        assertThat(view.materialVisits()).isEqualTo(4);
    }

    @Test
    void readsCourseDimensionWithDailyVisits() {
        UUID course = UUID.randomUUID();
        when(repository.dailyCourseVisits(course, from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 2)), 7L}));
        when(repository.courseStudentCount(course)).thenReturn(3L);
        when(repository.courseVisits(course, from, to)).thenReturn(7L);

        var view = statistics.object("course", course, from, to);

        assertThat(view.studentsTotal()).isEqualTo(3);
        assertThat(view.visitsInPeriod()).isEqualTo(7);
        assertThat(view.daily()).hasSize(2);
        assertThat(view.daily().getLast().visits()).isEqualTo(7);
    }

    @Test
    void readsSectionAndMaterialDimensions() {
        UUID section = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        when(repository.dailySectionVisits(section, from, to)).thenReturn(List.of());
        when(repository.sectionStudentCount(section)).thenReturn(2L);
        when(repository.sectionVisits(section, from, to)).thenReturn(4L);
        when(repository.dailyMaterialVisitsOf(material, from, to)).thenReturn(List.of());
        when(repository.materialStudentCount(material)).thenReturn(6L);
        when(repository.materialVisits(material, from, to)).thenReturn(9L);

        assertThat(statistics.object("section", section, from, to).studentsTotal()).isEqualTo(2);
        assertThat(statistics.object("material", material, from, to).visitsInPeriod()).isEqualTo(9);
    }

    @Test
    void rejectsUnknownDimension() {
        assertThatThrownBy(() -> statistics.object("unknown", UUID.randomUUID(), from, to))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }
}
