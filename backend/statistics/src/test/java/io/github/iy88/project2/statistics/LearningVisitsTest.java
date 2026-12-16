package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class LearningVisitsTest {
    private final LearningRepository repository = mock(LearningRepository.class);
    private final CoursePorts courses = mock(CoursePorts.class);
    private final LearningPorts.CourseRecordTitles titles = mock(LearningPorts.CourseRecordTitles.class);
    private final LearningVisits visits = new LearningVisits(new LearningVisitStore(repository), provider(courses),
            provider(titles));

    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID CONTENT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID VISIT = UUID.randomUUID();

    @Test
    void rolesDoNotImplyEligibilityForStudentAggregates() {
        assertThat(LearningVisits.roleOf(AccessLevel.PENDING_TEACHER)).isEqualTo(LearningPorts.ActorRole.STUDENT);
        assertThat(LearningVisits.roleOf(AccessLevel.STUDENT)).isEqualTo(LearningPorts.ActorRole.STUDENT);
        assertThat(LearningVisits.roleOf(AccessLevel.TEACHER)).isEqualTo(LearningPorts.ActorRole.TEACHER);
        assertThat(LearningVisits.roleOf(AccessLevel.ADMIN)).isEqualTo(LearningPorts.ActorRole.ADMIN);
    }

    @Test
    void pendingTeacherKeepsPersonalVisitWithoutEnteringStudentAggregates() {
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(active(COURSE, CONTENT));
        when(titles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList())).thenReturn(visibleSection());

        visits.confirm(ACCOUNT, AccessLevel.PENDING_TEACHER,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, SECTION));

        var captured = ArgumentCaptor.forClass(LearningVisitEntity.class);
        verify(repository).insertVisit(captured.capture());
        assertThat(captured.getValue().accountId()).isEqualTo(ACCOUNT);
        assertThat(captured.getValue().actorRole()).isEqualTo(LearningPorts.ActorRole.STUDENT);
        assertThat(captured.getValue().countsAsStudent()).isFalse();
    }

    @Test
    void publishedSectionIsRecordedOnce() {
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(active(COURSE, CONTENT));
        when(titles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList())).thenReturn(visibleSection());

        visits.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, SECTION));

        verify(repository).insertVisit(any(LearningVisitEntity.class));
    }

    @Test
    void sectionOfAnotherCourseIsNotFound() {
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(active(COURSE, CONTENT));
        when(titles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList()))
                .thenReturn(new LearningPorts.CourseTitles(Map.of(COURSE, "数据结构"), Map.of()));

        assertThatThrownBy(() -> visits.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, SECTION)))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("SECTION_NOT_FOUND");
                });
        verify(repository, never()).insertVisit(any());
    }

    @Test
    void repeatedVisitWithSamePayloadDoesNotInsertAgain() {
        var stored = new LearningVisitEntity(UUID.randomUUID(), ACCOUNT, COURSE, CONTENT, SECTION, VISIT,
                LearningPorts.ActorRole.STUDENT, true, Instant.now());
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.of(stored));

        visits.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, SECTION));

        verify(repository, never()).insertVisit(any());
        verifyNoInteractions(courses);
    }

    @Test
    void repeatedVisitForAnotherTargetConflicts() {
        var stored = new LearningVisitEntity(UUID.randomUUID(), ACCOUNT, COURSE, CONTENT, SECTION, VISIT,
                LearningPorts.ActorRole.STUDENT, true, Instant.now());
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> visits.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, UUID.randomUUID())))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("LEARNING_VISIT_CONFLICT");
                });
    }

    @Test
    void staleVersionIsRejected() {
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(active(COURSE, CONTENT));

        assertThatThrownBy(() -> visits.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, UUID.randomUUID(), SECTION)))
                .isInstanceOfSatisfying(LearningFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("COURSE_CONTENT_CHANGED"));
    }

    @Test
    void unpublishedCourseIsNotFound() {
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(active(UUID.randomUUID(), CONTENT));

        assertThatThrownBy(() -> visits.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, null)))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
    }

    @Test
    void missingCourseProviderIsUnavailable() {
        var unavailable = new LearningVisits(new LearningVisitStore(repository), provider(null), provider(null));
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> unavailable.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, null)))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(503));
    }

    @Test
    void missingTitleProviderIsUnavailableForSections() {
        var unavailable = new LearningVisits(new LearningVisitStore(repository), provider(courses), provider(null));
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(active(COURSE, CONTENT));

        assertThatThrownBy(() -> unavailable.confirm(ACCOUNT, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, SECTION)))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(503));
    }

    @Test
    void teacherRoleDoesNotCountAsStudent() {
        when(repository.findVisit(ACCOUNT, VISIT)).thenReturn(Optional.empty());
        when(courses.activeProjection(List.of(COURSE), List.of())).thenReturn(active(COURSE, CONTENT));

        visits.confirm(ACCOUNT, AccessLevel.TEACHER,
                new LearningViews.VisitRequest(VISIT, COURSE, CONTENT, null));

        var captor = org.mockito.ArgumentCaptor.forClass(LearningVisitEntity.class);
        verify(repository).insertVisit(captor.capture());
        assertThat(captor.getValue().countsAsStudent()).isFalse();
        assertThat(captor.getValue().actorRole()).isEqualTo(LearningPorts.ActorRole.TEACHER);
    }

    @SuppressWarnings("unchecked")
    static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private static LearningPorts.CourseTitles visibleSection() {
        return new LearningPorts.CourseTitles(Map.of(COURSE, "数据结构"),
                Map.of(new LearningPorts.SectionKey(COURSE, SECTION), "第一个概念"));
    }

    static CoursePorts.ActiveProjection active(UUID courseId, UUID contentId) {
        return new CoursePorts.ActiveProjection(List.of(new CoursePorts.ActiveCourse(courseId, contentId, 7L,
                Instant.now(), null, List.of())), List.of(), List.of(), List.of());
    }
}
