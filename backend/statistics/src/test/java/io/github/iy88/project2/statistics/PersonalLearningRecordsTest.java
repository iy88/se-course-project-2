package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PersonalLearningRecordsTest {
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final UUID MATERIAL = UUID.randomUUID();
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-16T00:00:00Z");
    private static final Instant EARLY = FROM.plusSeconds(60);
    private static final Instant LATE = FROM.plusSeconds(120);

    private final LearningRepository repository = mock(LearningRepository.class);
    private final LearningPorts.CourseRecordTitles courseTitles = mock(LearningPorts.CourseRecordTitles.class);
    private final LearningPorts.MaterialRecordTitles materialTitles = mock(LearningPorts.MaterialRecordTitles.class);
    private final PersonalLearningRecords records = new PersonalLearningRecords(repository,
            LearningVisitsTest.provider(courseTitles), LearningVisitsTest.provider(materialTitles));

    @BeforeEach
    void emptyFacts() {
        when(repository.ownCourseSections(any(), any(), any())).thenReturn(List.of());
        when(repository.ownMaterialOpens(any(), any(), any())).thenReturn(List.of());
    }

    @Test
    void emptyHistoryDoesNotNeedTitleProviders() {
        var result = records.read(ACCOUNT, FROM, TO);
        assertThat(result.courses()).isEmpty();
        assertThat(result.uncategorizedMaterials()).isEmpty();
        verifyNoInteractions(courseTitles, materialTitles);
    }

    @Test
    void materialOnlyHistoryRetainsVisibleSectionWithoutInventingASectionVisit() {
        when(repository.ownMaterialOpens(ACCOUNT, FROM, TO)).thenReturn(
                List.<Object[]>of(material(COURSE, SECTION, LATE)));
        var key = new LearningPorts.SectionKey(COURSE, SECTION);
        when(courseTitles.readCurrentTitles(ACCOUNT, List.of(COURSE), List.of(key)))
                .thenReturn(new LearningPorts.CourseTitles(Map.of(COURSE, "Current course"),
                        Map.of(key, "Current section")));
        when(materialTitles.readCurrentTitles(ACCOUNT, List.of(MATERIAL)))
                .thenReturn(Map.of(MATERIAL, "Current material"));

        var course = records.read(ACCOUNT, FROM, TO).courses().getFirst();
        assertThat(course.title()).isEqualTo("Current course");
        assertThat(course.sections()).isEmpty();
        assertThat(course.materials()).singleElement().satisfies(visit -> {
            assertThat(visit.sectionId()).isEqualTo(SECTION);
            assertThat(visit.title()).isEqualTo("Current material");
        });
        verify(courseTitles).readCurrentTitles(ACCOUNT, List.of(COURSE), List.of(key));
    }

    @Test
    void repeatedTargetsAreBatchedOnceAndUseCurrentNames() {
        when(repository.ownCourseSections(ACCOUNT, FROM, TO)).thenReturn(List.of(
                new Object[] {COURSE, SECTION, EARLY}, new Object[] {COURSE, SECTION, LATE}));
        when(repository.ownMaterialOpens(ACCOUNT, FROM, TO)).thenReturn(
                List.<Object[]>of(material(COURSE, SECTION, EARLY)));
        var key = new LearningPorts.SectionKey(COURSE, SECTION);
        when(courseTitles.readCurrentTitles(ACCOUNT, List.of(COURSE), List.of(key)))
                .thenReturn(new LearningPorts.CourseTitles(Map.of(COURSE, "Renamed course"),
                        Map.of(key, "Renamed section")));
        when(materialTitles.readCurrentTitles(ACCOUNT, List.of(MATERIAL)))
                .thenReturn(Map.of(MATERIAL, "Renamed material"));

        var course = records.read(ACCOUNT, FROM, TO).courses().getFirst();
        assertThat(course.title()).isEqualTo("Renamed course");
        assertThat(course.sections()).singleElement().satisfies(section -> {
            assertThat(section.title()).isEqualTo("Renamed section");
            assertThat(section.visitedAt()).isEqualTo(LATE);
        });
        verify(courseTitles).readCurrentTitles(ACCOUNT, List.of(COURSE), List.of(key));
        verify(materialTitles).readCurrentTitles(ACCOUNT, List.of(MATERIAL));
    }

    @Test
    void hiddenSectionFallsBackToItsVisibleCourse() {
        when(repository.ownCourseSections(ACCOUNT, FROM, TO))
                .thenReturn(List.<Object[]>of(new Object[] {COURSE, SECTION, LATE}));
        when(repository.ownMaterialOpens(ACCOUNT, FROM, TO))
                .thenReturn(List.<Object[]>of(material(COURSE, SECTION, EARLY)));
        when(courseTitles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList()))
                .thenReturn(new LearningPorts.CourseTitles(Map.of(COURSE, "Visible course"), Map.of()));
        when(materialTitles.readCurrentTitles(any(), anyList())).thenReturn(Map.of(MATERIAL, "Visible material"));

        var course = records.read(ACCOUNT, FROM, TO).courses().getFirst();
        assertThat(course.sections()).isEmpty();
        assertThat(course.materials().getFirst().sectionId()).isNull();
    }

    @Test
    void invisibleParentDoesNotHideAnIndependentlyVisibleMaterial() {
        when(repository.ownMaterialOpens(ACCOUNT, FROM, TO))
                .thenReturn(List.<Object[]>of(material(COURSE, SECTION, EARLY)));
        when(courseTitles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList()))
                .thenReturn(new LearningPorts.CourseTitles(Map.of(), Map.of()));
        when(materialTitles.readCurrentTitles(any(), anyList())).thenReturn(Map.of(MATERIAL, "Visible material"));

        var result = records.read(ACCOUNT, FROM, TO);
        assertThat(result.courses()).isEmpty();
        assertThat(result.uncategorizedMaterials()).singleElement().satisfies(material -> {
            assertThat(material.materialId()).isEqualTo(MATERIAL);
            assertThat(material.source()).isEqualTo("UNKNOWN");
        });
    }

    @Test
    void titleDependencyFailureIsUnavailableInsteadOfAnEmptyHistory() {
        when(repository.ownMaterialOpens(ACCOUNT, FROM, TO))
                .thenReturn(List.<Object[]>of(material(null, null, EARLY)));
        when(materialTitles.readCurrentTitles(any(), anyList())).thenThrow(new IllegalStateException("Unavailable"));

        assertThatThrownBy(() -> records.read(ACCOUNT, FROM, TO))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(503));
        verifyNoInteractions(courseTitles);
    }

    @Test
    void invalidWindowFailsBeforeReadingFacts() {
        assertThatThrownBy(() -> records.read(ACCOUNT, TO, FROM))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(400));
        assertThatThrownBy(() -> records.read(ACCOUNT, FROM, FROM)).isInstanceOf(LearningFailure.class);
        verifyNoInteractions(repository, courseTitles, materialTitles);
    }

    private static Object[] material(UUID course, UUID section, Instant occurredAt) {
        return new Object[] {MATERIAL, course, section, LearningPorts.MaterialSource.SECTION_PAGE, occurredAt};
    }
}
