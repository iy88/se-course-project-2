package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class CourseMaintenanceNotificationsTest {
    private final Instant now = Instant.parse("2026-12-04T12:00:00Z");

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void reviewRejectionRemindsQualifiedMaintainersOrAdministrators() {
        UUID courseId = UUID.randomUUID();
        UUID teacherA = UUID.randomUUID();
        UUID teacherB = UUID.randomUUID();
        UUID administrator = UUID.randomUUID();
        CourseRepository repo = mock(CourseRepository.class);
        CourseAccountNames names = mock(CourseAccountNames.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        ActiveAdministratorReader readers = mock(ActiveAdministratorReader.class);
        when(names.displayNames(anyCollection())).thenReturn(Map.of());
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(courseId, teacherA),
                maintainer(courseId, teacherB)));
        CourseReviewRequestEntity request = openRequest(courseId);
        when(repo.request(request.id, true)).thenReturn(Optional.of(request));
        List<CourseMaintenanceItemEntity> items = new ArrayList<>();
        org.mockito.Mockito.doAnswer(call -> {
            if (call.getArgument(0) instanceof CourseMaintenanceItemEntity item) {
                items.add(item);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.maintenanceItemByRequest(request.id)).thenAnswer(call ->
                items.stream().filter(item -> item.sourceReviewRequestId.equals(request.id)).findFirst());
        CourseReviewService service = new CourseReviewService(repo, provider(names), provider(null),
                provider((PublicationPort) null), mock(CourseIndexOutbox.class), provider(registration),
                provider(readers));

        service.decide(admin(), request.id, new CourseReviewService.Decision("REJECT", null, "需修改",
                true, "补充资料"));

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        NotificationIntent intent = captor.getValue();
        assertThat(intent.eventType()).isEqualTo(NotificationEvents.COURSE_POOL_AVAILABLE);
        assertThat(intent.eventKey()).isEqualTo("history:1");
        assertThat(intent.recipientIds()).containsExactlyInAnyOrder(teacherA, teacherB);
        assertThat(intent.transferId()).isNull();
        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.disposition).isEqualTo("SHARED_POOL");
            assertThat(item.id).isEqualTo(intent.subjectId());
        });

        CourseReviewRequestEntity fallbackRequest = openRequest(courseId);
        when(repo.request(fallbackRequest.id, true)).thenReturn(Optional.of(fallbackRequest));
        when(repo.maintainers(courseId)).thenReturn(List.of());
        when(readers.listActiveAdministratorIds()).thenReturn(Set.of(administrator));
        NotificationRegistration fallbackRegistration = mock(NotificationRegistration.class);
        CourseReviewService fallback = new CourseReviewService(repo, provider(names), provider(null),
                provider((PublicationPort) null), mock(CourseIndexOutbox.class), provider(fallbackRegistration),
                provider(readers));

        fallback.decide(admin(), fallbackRequest.id, new CourseReviewService.Decision("REJECT", null, "需修改",
                true, "补充资料"));

        ArgumentCaptor<NotificationIntent> fallbackCaptor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(fallbackRegistration).register(fallbackCaptor.capture());
        assertThat(fallbackCaptor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_ADMIN_FALLBACK);
        assertThat(fallbackCaptor.getValue().recipientIds()).containsExactly(administrator);
    }

    @Test
    void administratorReadFailureAndRegistrationFailurePropagateForRollback() {
        UUID courseId = UUID.randomUUID();
        CourseRepository repo = mock(CourseRepository.class);
        CourseAccountNames names = mock(CourseAccountNames.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        ActiveAdministratorReader readers = mock(ActiveAdministratorReader.class);
        when(names.displayNames(anyCollection())).thenReturn(Map.of());
        when(names.eligibleMaintainer(any())).thenReturn(false);
        when(repo.maintainers(courseId)).thenReturn(List.of());
        when(repo.nextMaintenanceSeq(any())).thenReturn(1);
        org.mockito.Mockito.doThrow(new ActiveAdministratorReader.Unavailable(null))
                .when(readers).listActiveAdministratorIds();
        CourseMaintenanceItemEntity item = item(courseId, "SHARED_POOL", null);
        UUID assigneeId = UUID.randomUUID();
        when(names.eligibleMaintainer(assigneeId)).thenReturn(true);
        when(repo.maintenanceItem(item.id, true)).thenReturn(Optional.of(item));
        CourseMaintenanceService service = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider(registration), provider(readers));
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.empty());
        item.assigneeId = assigneeId;
        item.disposition = "ASSIGNED";

        assertThatThrownBy(() -> service.act(new CourseSupport.Actor(assigneeId, "TEACHER", false),
                item.id, new CourseMaintenanceService.ActionInput("RETURN_TO_POOL", 1, null, null, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        verify(registration, org.mockito.Mockito.never()).register(any());

        org.mockito.Mockito.doReturn(Set.of(UUID.randomUUID()))
                .when(readers).listActiveAdministratorIds();
        org.mockito.Mockito.doThrow(new IllegalStateException("registration failed"))
                .when(registration).register(any());
        UUID assignedId = UUID.randomUUID();
        when(names.eligibleMaintainer(assignedId)).thenReturn(true);
        CourseMaintenanceItemEntity assigned = item(courseId, "ASSIGNED", assignedId);
        when(repo.maintenanceItem(assigned.id, true)).thenReturn(Optional.of(assigned));
        when(repo.pendingTransfer(assigned.id)).thenReturn(Optional.empty());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.act(new CourseSupport.Actor(assignedId,
                "TEACHER", false), assigned.id,
                new CourseMaintenanceService.ActionInput("RETURN_TO_POOL", 1, null, null, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("registration failed");
    }

    @Test
    void maintenanceActionsRegisterTransferAssignmentAndPoolIntents() {
        UUID courseId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        CourseRepository repo = mock(CourseRepository.class);
        CourseAccountNames names = mock(CourseAccountNames.class);
        NotificationRegistration registration = mock(NotificationRegistration.class);
        ActiveAdministratorReader readers = mock(ActiveAdministratorReader.class);
        when(names.displayNames(anyCollection())).thenReturn(Map.of());
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId)));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(courseId, actorId), maintainer(courseId, target)));
        CourseMaintenanceService service = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider(registration), provider(readers));

        CourseMaintenanceItemEntity assigned = item(courseId, "ASSIGNED", actorId);
        when(repo.maintenanceItem(assigned.id, true)).thenReturn(Optional.of(assigned));
        when(repo.pendingTransfer(assigned.id)).thenReturn(Optional.empty());
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        when(repo.nextMaintenanceSeq(assigned.id)).thenReturn(2);
        CourseMaintenanceService.ActionInput requestTransfer = new CourseMaintenanceService.ActionInput(
                "REQUEST_TRANSFER", 1, target, null, null, null);

        service.act(new CourseSupport.Actor(actorId, "TEACHER", false), assigned.id, requestTransfer);

        ArgumentCaptor<Object> persisted = ArgumentCaptor.forClass(Object.class);
        verify(repo, org.mockito.Mockito.atLeastOnce()).persist(persisted.capture());
        CourseMaintenanceTransferEntity transfer = persisted.getAllValues().stream()
                .filter(CourseMaintenanceTransferEntity.class::isInstance)
                .map(CourseMaintenanceTransferEntity.class::cast).findFirst().orElseThrow();
        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        assertThat(captor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_REQUESTED);
        assertThat(captor.getValue().transferId()).isEqualTo(transfer.id);
        assertThat(captor.getValue().recipientIds()).containsExactly(target);
        assertThat(captor.getValue().eventKey()).isEqualTo("history:2");

        UUID fallbackTarget = UUID.randomUUID();
        when(names.eligibleMaintainer(fallbackTarget)).thenReturn(true);
        CourseMaintenanceItemEntity fallback = item(courseId, "ADMIN_PENDING", null);
        when(repo.maintenanceItem(fallback.id, true)).thenReturn(Optional.of(fallback));
        when(repo.isMaintainer(courseId, fallbackTarget)).thenReturn(false);
        when(repo.nextMaintenanceSeq(fallback.id)).thenReturn(3);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of());
        NotificationRegistration fallbackRegistration = mock(NotificationRegistration.class);
        CourseMaintenanceService fallbackService = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider(fallbackRegistration), provider(readers));

        fallbackService.act(admin(), fallback.id, new CourseMaintenanceService.ActionInput("ASSIGN_FALLBACK", 1,
                fallbackTarget, null, null, null));

        ArgumentCaptor<NotificationIntent> assignedIntent = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(fallbackRegistration).register(assignedIntent.capture());
        assertThat(assignedIntent.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_ASSIGNED);
        assertThat(assignedIntent.getValue().recipientIds()).containsExactly(fallbackTarget);
        assertThat(fallback.assigneeId).isEqualTo(fallbackTarget);

        CourseMaintenanceItemEntity poolItem = item(courseId, "ASSIGNED", actorId);
        when(repo.maintenanceItem(poolItem.id, true)).thenReturn(Optional.of(poolItem));
        when(repo.pendingTransfer(poolItem.id)).thenReturn(Optional.empty());
        when(repo.nextMaintenanceSeq(poolItem.id)).thenReturn(4);
        NotificationRegistration poolRegistration = mock(NotificationRegistration.class);
        CourseMaintenanceService poolService = new CourseMaintenanceService(repo, provider(names), provider(null),
                provider(poolRegistration), provider(readers));

        poolService.act(new CourseSupport.Actor(actorId, "TEACHER", false), poolItem.id,
                new CourseMaintenanceService.ActionInput("RETURN_TO_POOL", 1, null, null, null, null));

        ArgumentCaptor<NotificationIntent> poolIntent = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(poolRegistration).register(poolIntent.capture());
        assertThat(poolIntent.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_POOL_AVAILABLE);
        assertThat(poolIntent.getValue().recipientIds()).containsExactlyInAnyOrder(actorId, target);
    }

    private static CourseSupport.Actor admin() {
        return new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
    }

    private CourseReviewRequestEntity openRequest(UUID courseId) {
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = UUID.randomUUID();
        request.courseId = courseId;
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = UUID.randomUUID();
        request.submittedAt = now;
        return request;
    }

    private CourseMaintenanceItemEntity item(UUID courseId, String disposition, UUID assigneeId) {
        CourseMaintenanceItemEntity item = new CourseMaintenanceItemEntity();
        item.id = UUID.randomUUID();
        item.courseId = courseId;
        item.sourceReviewRequestId = UUID.randomUUID();
        item.requirement = "补充内容";
        item.status = "OPEN";
        item.disposition = disposition;
        item.assigneeId = assigneeId;
        item.revision = 1;
        item.createdAt = now;
        item.updatedAt = now;
        return item;
    }

    private CourseMaintainerEntity maintainer(UUID courseId, UUID accountId) {
        CourseMaintainerEntity entity = new CourseMaintainerEntity();
        entity.id = UUID.randomUUID();
        entity.courseId = courseId;
        entity.accountId = accountId;
        return entity;
    }

    private CourseEntity course(UUID courseId) {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "课程";
        return course;
    }
}
