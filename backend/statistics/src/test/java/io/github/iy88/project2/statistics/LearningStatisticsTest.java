package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class LearningStatisticsTest {
    private final LearningRepository repository = mock(LearningRepository.class);
    private final LearningPorts.MaterialRecordTitles materials = mock(LearningPorts.MaterialRecordTitles.class);
    private final LearningStatistics statistics = new LearningStatistics(repository, materials);
    private final Instant from = Instant.parse("2026-12-01T00:00:00Z");
    private final Instant to = Instant.parse("2026-12-03T00:00:00Z");

    @Test
    void materialCountRequiresAnOpenablePublicMaterial() {
        UUID viewer = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        assertThatThrownBy(() -> statistics.materialCount(viewer, material))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        verifyNoInteractions(repository);

        when(materials.readCurrentTitles(viewer, List.of(material))).thenReturn(Map.of(material, "讲义.pdf"));
        assertThat(statistics.materialCount(viewer, material).studentVisits()).isZero();
        when(repository.materialStudentCount(material)).thenReturn(4L);
        assertThat(statistics.materialCount(viewer, material).studentVisits()).isEqualTo(4);
    }

    @Test
    void returnsOnlyFactDaysWithAsiaShanghaiWindowsClippedToTheQuery() {
        when(repository.learningTotals(from, to)).thenReturn(List.of(
                new Object[] {null, 3L, 5L, 2L, 4L, 1L},
                new Object[] {java.sql.Date.valueOf(LocalDate.of(2026, 12, 1)), 3L, 5L, 2L, 0L, 0L},
                new Object[] {java.sql.Date.valueOf(LocalDate.of(2026, 12, 3)), 1L, 0L, 0L, 4L, 1L}));

        var view = statistics.overview(from, to);

        assertThat(view.daily()).hasSize(2);
        var first = view.daily().getFirst();
        assertThat(first.bucketFrom()).isEqualTo(from);
        assertThat(first.bucketTo()).isEqualTo(Instant.parse("2026-12-01T16:00:00Z"));
        assertThat(first.activeStudents()).isEqualTo(3);
        assertThat(first.courseVisits()).isEqualTo(5);
        assertThat(first.sectionVisits()).isEqualTo(2);
        assertThat(first.materialVisits()).isZero();
        var last = view.daily().getLast();
        assertThat(last.bucketFrom()).isEqualTo(Instant.parse("2026-12-02T16:00:00Z"));
        assertThat(last.bucketTo()).isEqualTo(to);
        assertThat(last.activeStudents()).isOne();
        assertThat(last.questionCount()).isOne();
        assertThat(last.materialVisits()).isEqualTo(4);
        assertThat(view.activeStudents()).isEqualTo(3);
        assertThat(view.materialVisits()).isEqualTo(4);
    }

    @Test
    void readsCourseDimensionWithOnlyFactDaysAndFullBeijingDayWindow() {
        UUID course = UUID.randomUUID();
        when(repository.dailyCourseVisits(course, from, to)).thenReturn(List.<Object[]>of(new Object[] {
                java.sql.Date.valueOf(LocalDate.of(2026, 12, 2)), 7L}));
        when(repository.courseStudentCount(course)).thenReturn(3L);
        when(repository.courseVisits(course, from, to)).thenReturn(7L);

        var view = statistics.object("course", course, from, to);

        assertThat(view.studentsTotal()).isEqualTo(3);
        assertThat(view.visitsInPeriod()).isEqualTo(7);
        assertThat(view.daily()).singleElement().satisfies(bucket -> {
            assertThat(bucket.bucketFrom()).isEqualTo(Instant.parse("2026-12-01T16:00:00Z"));
            assertThat(bucket.bucketTo()).isEqualTo(Instant.parse("2026-12-02T16:00:00Z"));
            assertThat(bucket.visits()).isEqualTo(7);
        });
    }

    @Test
    void emptyDailyFactsStayEmptyWithoutSynthesizingZeroDays() {
        UUID section = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        when(repository.dailySectionVisits(section, from, to)).thenReturn(List.of());
        when(repository.sectionStudentCount(section)).thenReturn(2L);
        when(repository.sectionVisits(section, from, to)).thenReturn(0L);
        when(repository.dailyMaterialVisitsOf(material, from, to)).thenReturn(List.of());
        when(repository.materialStudentCount(material)).thenReturn(6L);
        when(repository.materialVisits(material, from, to)).thenReturn(0L);

        assertThat(statistics.object("section", section, from, to).daily()).isEmpty();
        assertThat(statistics.object("material", material, from, to).daily()).isEmpty();
    }

    @Test
    void rejectsUnknownDimension() {
        assertThatThrownBy(() -> statistics.object("unknown", UUID.randomUUID(), from, to))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }
}
