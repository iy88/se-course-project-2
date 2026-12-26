package io.github.iy88.project2.qa.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QaSourceAccessTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000041");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000042");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000043");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000044");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000045");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000046");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000047");
    private static final Instant NOW = Instant.parse("2026-12-21T05:00:00Z");

    private final CoursePorts courses = mock(CoursePorts.class);
    private final LearningPorts.CourseRecordTitles titles = mock(LearningPorts.CourseRecordTitles.class);
    private final MaterialSourcePorts materials = mock(MaterialSourcePorts.class);
    private QaSourceAccess access;

    @BeforeEach
    void setup() {
        access = new QaSourceAccess(courses, titles, materials);
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(new CoursePorts.ActiveProjection(List.of(new CoursePorts.ActiveCourse(COURSE, UUID.randomUUID(), 1, NOW, null, List.of())), List.of(), List.of(), List.of()));
        when(titles.readCurrentTitles(ACTOR, List.of(COURSE), List.of()))
                .thenReturn(new LearningPorts.CourseTitles(Map.of(COURSE, "数据结构"), Map.of()));
    }

    @Test
    void directAndCourseOriginsFreezeVerifiedFieldsAndTitles() {
        assertThat(access.verifyOrigin(ACTOR, QaPorts.OriginType.DIRECT, null, null, null).type())
                .isEqualTo(QaPorts.OriginType.DIRECT);

        var course = access.verifyOrigin(ACTOR, QaPorts.OriginType.COURSE, COURSE, null, null);
        assertThat(course.courseId()).isEqualTo(COURSE);
        assertThat(course.titleSnapshots().courseTitle()).isEqualTo("数据结构");
        assertThat(course.sectionId()).isNull();
    }

    @Test
    void sectionRequiresAnActivePublishedSection() {
        var key = new LearningPorts.SectionKey(COURSE, SECTION);
        when(titles.readCurrentTitles(ACTOR, List.of(COURSE), List.of(key))).thenReturn(
                new LearningPorts.CourseTitles(Map.of(COURSE, "数据结构"), Map.of(key, "线性表")));

        var section = access.verifyOrigin(ACTOR, QaPorts.OriginType.SECTION, COURSE, SECTION, null);
        assertThat(section.sectionId()).isEqualTo(SECTION);
        assertThat(section.titleSnapshots().sectionTitle()).isEqualTo("线性表");

        when(titles.readCurrentTitles(ACTOR, List.of(COURSE), List.of(key))).thenReturn(
                new LearningPorts.CourseTitles(Map.of(COURSE, "数据结构"), Map.of()));
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.SECTION, COURSE, SECTION, null))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
    }

    @Test
    void materialOriginRequiresCurrentOpenabilityAndExactSourceBinding() {
        var snapshot = new MaterialSourcePorts.VersionSnapshot(MATERIAL, VERSION, FILE, "notes.pdf", "application/pdf", OBJECT, "线性表讲义", "v1", NOW, "AVAILABLE", "fingerprint", 2L, "hash", true);
        when(materials.findVersionSnapshot(VERSION)).thenReturn(Optional.of(snapshot));
        when(materials.isOpenable(VERSION)).thenReturn(new MaterialSourcePorts.Openable(true, null));
        when(courses.activeProjection(List.of(COURSE), List.of(MATERIAL))).thenReturn(
                new CoursePorts.ActiveProjection(List.of(), List.of(new CoursePorts.Binding(UUID.randomUUID(), new CoursePorts.SectionContext(COURSE, UUID.randomUUID(), SECTION), MATERIAL)), List.of(), List.of()));

        var origin = access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL, COURSE, null, VERSION);
        assertThat(origin.materialVersionId()).isEqualTo(VERSION);
        assertThat(origin.titleSnapshots().materialTitle()).isEqualTo("线性表讲义");
        assertThat(origin.titleSnapshots().courseTitle()).isEqualTo("数据结构");
        var key = new LearningPorts.SectionKey(COURSE, SECTION);
        when(titles.readCurrentTitles(ACTOR, List.of(COURSE), List.of(key))).thenReturn(
                new LearningPorts.CourseTitles(Map.of(COURSE, "数据结构"), Map.of(key, "线性表")));
        assertThat(access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL, COURSE, SECTION, VERSION)
                .sectionId()).isEqualTo(SECTION);
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL,
                COURSE, UUID.randomUUID(), VERSION)).isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL, null, null, VERSION))
                .isInstanceOf(QaAttachmentFailure.class);

        when(materials.isOpenable(VERSION)).thenReturn(
                new MaterialSourcePorts.Openable(false, "MATERIAL_OFF_SHELF"));
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL, COURSE, null, VERSION))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
    }

    @Test
    void materialOriginRejectsUnboundCourseAndMapsUnknownMaterialStateToUnavailable() {
        var snapshot = new MaterialSourcePorts.VersionSnapshot(MATERIAL, VERSION, FILE, "notes.pdf", "application/pdf", OBJECT, "线性表讲义", "v1", NOW, "AVAILABLE", "fingerprint", 2L, "hash", true);
        when(materials.findVersionSnapshot(VERSION)).thenReturn(Optional.of(snapshot));
        when(materials.isOpenable(VERSION)).thenReturn(new MaterialSourcePorts.Openable(true, null));
        when(courses.activeProjection(List.of(COURSE), List.of(MATERIAL))).thenReturn(
                new CoursePorts.ActiveProjection(List.of(), List.of(), List.of(), List.of()));
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL, COURSE, null, VERSION))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));

        when(materials.isOpenable(VERSION)).thenThrow(new IllegalStateException("lookup down"));
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL, COURSE, null, VERSION))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));

        org.mockito.Mockito.doReturn(new MaterialSourcePorts.Openable(true, null))
                .when(materials).isOpenable(VERSION);
        org.mockito.Mockito.doThrow(new IllegalStateException("lookup down"))
                .when(materials).findVersionSnapshot(VERSION);
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.MATERIAL, COURSE, null, VERSION))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
    }

    @Test
    void inactiveCourseIsNotVisible() {
        UUID other = UUID.fromString("00000000-0000-4000-8000-000000000048");
        when(courses.activeProjection(List.of(other), List.of())).thenReturn(
                new CoursePorts.ActiveProjection(List.of(), List.of(), List.of(), List.of()));
        assertThatThrownBy(() -> access.verifyOrigin(ACTOR, QaPorts.OriginType.COURSE, other, null, null))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
    }
}
