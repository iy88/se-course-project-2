package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CourseReviewNotificationsTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final NotificationRegistration registration = mock(NotificationRegistration.class);
    private final ActiveAdministratorReader readers = mock(ActiveAdministratorReader.class);
    private final CourseIndexOutbox indexOutbox = mock(CourseIndexOutbox.class);
    private final UUID courseId = UUID.randomUUID();
    private final UUID adminA = UUID.randomUUID();
    private final UUID adminB = UUID.randomUUID();
    private final UUID teacher = UUID.randomUUID();

    @Test
    void submitNotifiesAllActiveAdminsOnceAndReplayDoesNotRepeat() {
        CourseEntity course = course(false);
        CourseContentEntity draft = draft();
        List<CourseReviewRequestEntity> requests = new ArrayList<>();
        stubSubmit(course, draft, requests);
        when(readers.listActiveAdministratorIds()).thenReturn(Set.of(adminB, adminA));
        when(names.eligibleMaintainer(any())).thenReturn(true);
        CourseReviewService service = service();

        var submitted = service.submit(teacherActor(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "请审核"));

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        NotificationIntent intent = captor.getValue();
        assertThat(intent.subjectType()).isEqualTo(NotificationEvents.COURSE_REVIEW_REQUEST);
        assertThat(intent.subjectId()).isEqualTo(submitted.requestId());
        assertThat(intent.eventKey()).isEqualTo("submitted");
        assertThat(intent.eventType()).isEqualTo(NotificationEvents.COURSE_REVIEW_SUBMITTED);
        assertThat(intent.recipientIds()).containsExactlyInAnyOrder(adminA, adminB);
        assertThat(intent.recipientIds()).doesNotContain(teacher);
        assertThat(intent.transferId()).isNull();

        when(repo.openRequest(courseId)).thenReturn(Optional.of(requests.getFirst()));
        assertThatThrownBy(() -> service.submit(teacherActor(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "重复")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REVIEW_REQUEST_EXISTS"));
        verify(registration, times(1)).register(any());
    }

    @Test
    void offlineSubmitNotifiesActiveAdministratorsAndEmptyAudienceSkipsRegistration() {
        CourseEntity course = course(true);
        CourseSnapshotEntity snapshot = new CourseSnapshotEntity();
        snapshot.id = UUID.randomUUID();
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher)).thenReturn(true);
        when(repo.openRequest(courseId)).thenReturn(Optional.empty());
        when(repo.latestPublishedSnapshot(courseId)).thenReturn(Optional.of(snapshot));
        org.mockito.Mockito.doReturn(Set.of(adminA)).when(readers).listActiveAdministratorIds();
        CourseReviewService service = service();

        var submitted = service.submitOffline(teacherActor(), courseId,
                new CourseReviewService.OfflineSubmission("维护下线"));

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        assertThat(captor.getValue().subjectId()).isEqualTo(submitted.requestId());
        assertThat(captor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_REVIEW_SUBMITTED);
        assertThat(captor.getValue().recipientIds()).containsExactly(adminA);

        NotificationRegistration emptyRegistration = mock(NotificationRegistration.class);
        when(readers.listActiveAdministratorIds()).thenReturn(Set.of());
        when(repo.openRequest(courseId)).thenReturn(Optional.empty());
        CourseReviewService emptyService = new CourseReviewService(repo, names, mock(MaterialPorts.class),
                mock(PublicationPort.class), indexOutbox,
                CourseTestSupport.workflow(repo, names, emptyRegistration, readers));
        emptyService.submitOffline(teacherActor(), courseId, new CourseReviewService.OfflineSubmission("再次下线"));
        verify(emptyRegistration, never()).register(any());
    }

    @Test
    void administratorReadFailureAndRegistrationFailureAbortSubmission() {
        CourseEntity course = course(false);
        CourseContentEntity draft = draft();
        stubSubmit(course, draft, new ArrayList<>());
        when(readers.listActiveAdministratorIds()).thenThrow(new ActiveAdministratorReader.Unavailable(null));
        CourseReviewService service = service();

        assertThatThrownBy(() -> service.submit(teacherActor(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "请审核")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        verify(registration, never()).register(any());

        org.mockito.Mockito.doReturn(Set.of(adminA)).when(readers).listActiveAdministratorIds();
        org.mockito.Mockito.doThrow(new IllegalStateException("registration failed"))
                .when(registration).register(any());
        assertThatThrownBy(() -> service.submit(teacherActor(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "请审核")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("registration failed");
    }

    private CourseReviewService service() {
        return new CourseReviewService(repo, names, mock(MaterialPorts.class), mock(PublicationPort.class),
                indexOutbox, CourseTestSupport.workflow(repo, names, registration, readers));
    }

    private CourseSupport.Actor teacherActor() {
        return new CourseSupport.Actor(teacher, "TEACHER", false);
    }

    private CourseEntity course(boolean published) {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "示例课程";
        course.draftRevision = 1;
        if (published) {
            course.currentPublishedContentId = UUID.randomUUID();
        }
        return course;
    }

    private CourseContentEntity draft() {
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        draft.kind = "DRAFT";
        draft.name = "示例课程";
        draft.intro = "简介";
        return draft;
    }

    private void stubSubmit(CourseEntity course, CourseContentEntity draft,
            List<CourseReviewRequestEntity> requests) {
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher)).thenReturn(true);
        when(repo.openRequest(courseId)).thenReturn(Optional.empty());
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.chapters(draft.id)).thenReturn(List.of());
        when(repo.sections(draft.id)).thenReturn(List.of());
        when(repo.bindings(draft.id)).thenReturn(List.of());
        when(repo.references(draft.id)).thenReturn(List.of());
        when(repo.contentTags(draft.id)).thenReturn(List.of());
        when(repo.categoryRenames(draft.id)).thenReturn(List.of());
        when(repo.tagRenames(draft.id)).thenReturn(List.of());
        when(repo.maintenanceItemByRequest(any())).thenReturn(Optional.empty());
        when(repo.reviewMaterials(any())).thenReturn(List.of());
        org.mockito.Mockito.doAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof CourseReviewRequestEntity request) {
                requests.add(request);
            }
            return null;
        }).when(repo).persist(any(CourseReviewRequestEntity.class));
    }
}
