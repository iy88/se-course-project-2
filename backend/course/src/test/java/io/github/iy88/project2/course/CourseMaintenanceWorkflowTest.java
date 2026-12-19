package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CourseMaintenanceWorkflowTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final NotificationRegistration notifications = mock(NotificationRegistration.class);
    private final ActiveAdministratorReader administrators = mock(ActiveAdministratorReader.class);
    private final CourseSupport.Actor admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
    private final UUID courseId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-04T12:00:00Z");
    private final CourseMaintenanceWorkflow workflow =
            CourseTestSupport.workflow(repo, names, notifications, administrators);

    @BeforeEach
    void setUp() {
        when(names.displayNames(anyCollection())).thenReturn(Map.of());
    }

    @Test
    void addingMaintainerToSharedPoolRemindsOnlyTheNewRecipient() {
        UUID existing = UUID.randomUUID();
        UUID added = UUID.randomUUID();
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(existing), maintainer(added)));
        CourseMaintenanceItemEntity item = item("SHARED_POOL", null);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(4);

        workflow.reevaluateAfterMaintainerChange(courseId, admin, Set.of(added), Set.of(), now);

        assertThat(item.revision).isEqualTo(2);
        ArgumentCaptor<CourseMaintenanceEventEntity> eventCaptor =
                ArgumentCaptor.forClass(CourseMaintenanceEventEntity.class);
        verify(repo).persist(eventCaptor.capture());
        assertThat(eventCaptor.getValue().action).isEqualTo("POOL_RECIPIENT_ADDED");
        ArgumentCaptor<NotificationIntent> intentCaptor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(notifications).register(intentCaptor.capture());
        NotificationIntent intent = intentCaptor.getValue();
        assertThat(intent.eventType()).isEqualTo(NotificationEvents.COURSE_POOL_AVAILABLE);
        assertThat(intent.eventKey()).isEqualTo("history:4");
        assertThat(intent.recipientIds()).containsExactly(added);
        assertThat(intent.transferId()).isNull();
    }

    @Test
    void removingLastMaintainerMovesUnassignedItemToAdminFallback() {
        when(names.eligibleMaintainer(any())).thenReturn(false);
        when(repo.maintainers(courseId)).thenReturn(List.of());
        UUID administrator = UUID.randomUUID();
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(administrator));
        CourseMaintenanceItemEntity item = item("SHARED_POOL", null);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2);

        workflow.reevaluateAfterMaintainerChange(courseId, admin, Set.of(), Set.of(UUID.randomUUID()), now);

        assertThat(item.disposition).isEqualTo("ADMIN_PENDING");
        assertThat(item.revision).isEqualTo(2);
        ArgumentCaptor<NotificationIntent> intentCaptor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(notifications).register(intentCaptor.capture());
        assertThat(intentCaptor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_ADMIN_FALLBACK);
        assertThat(intentCaptor.getValue().recipientIds()).containsExactly(administrator);
        assertThat(intentCaptor.getValue().eventKey()).isEqualTo("history:2");
    }

    @Test
    void emptyAdministratorSnapshotKeepsQueueItemWithoutIntentButReadFailureFails() {
        when(names.eligibleMaintainer(any())).thenReturn(false);
        when(repo.maintainers(courseId)).thenReturn(List.of());
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of());
        CourseMaintenanceItemEntity item = item("SHARED_POOL", null);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2);

        workflow.reevaluateAfterMaintainerChange(courseId, admin, Set.of(), Set.of(UUID.randomUUID()), now);

        assertThat(item.disposition).isEqualTo("ADMIN_PENDING");
        verify(notifications, never()).register(any());

        CourseMaintenanceItemEntity another = item("SHARED_POOL", null);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(another));
        when(repo.nextMaintenanceSeq(another.id)).thenReturn(2);
        when(administrators.listActiveAdministratorIds()).thenThrow(new ActiveAdministratorReader.Unavailable(null));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                workflow.reevaluateAfterMaintainerChange(courseId, admin, Set.of(), Set.of(), now))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void ineligibleAssigneeIsClearedAndPendingTransferAutoClosed() {
        UUID removed = UUID.randomUUID();
        when(names.eligibleMaintainer(removed)).thenReturn(false);
        when(names.administrator(any())).thenReturn(false);
        when(repo.maintainers(courseId)).thenReturn(List.of());
        when(administrators.listActiveAdministratorIds()).thenReturn(Set.of());
        CourseMaintenanceItemEntity item = item("ASSIGNED", removed);
        CourseMaintenanceTransferEntity transfer = transfer(item.id, removed, UUID.randomUUID());
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.of(transfer));
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2, 3);

        workflow.reevaluateAfterMaintainerChange(courseId, admin, Set.of(), Set.of(removed), now);

        assertThat(item.assigneeId).isNull();
        assertThat(item.disposition).isEqualTo("ADMIN_PENDING");
        assertThat(transfer.status).isEqualTo("AUTO_CLOSED");
        assertThat(transfer.closeReason).isEqualTo("ASSIGNEE_CHANGED");
        verify(notifications, never()).register(any());
    }

    @Test
    void removedTransferTargetOnlyClosesThePendingInvitation() {
        UUID assignee = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        when(names.eligibleMaintainer(assignee)).thenReturn(true);
        when(names.administrator(any())).thenReturn(false);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(assignee)));
        CourseMaintenanceItemEntity item = item("ASSIGNED", assignee);
        CourseMaintenanceTransferEntity transfer = transfer(item.id, assignee, target);
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.of(transfer));
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2);

        workflow.reevaluateAfterMaintainerChange(courseId, admin, Set.of(), Set.of(target), now);

        assertThat(item.assigneeId).isEqualTo(assignee);
        assertThat(transfer.status).isEqualTo("AUTO_CLOSED");
        assertThat(transfer.closeReason).isEqualTo("TARGET_INELIGIBLE");
        ArgumentCaptor<NotificationIntent> intentCaptor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(notifications).register(intentCaptor.capture());
        assertThat(intentCaptor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_RESOLVED);
        assertThat(intentCaptor.getValue().eventKey()).isEqualTo("history:2");
        assertThat(intentCaptor.getValue().recipientIds()).containsExactly(assignee);
        assertThat(intentCaptor.getValue().transferId()).isNull();
    }

    @Test
    void accountEligibilityLossReassignsAndReplayWritesNothing() {
        UUID assignee = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        when(names.eligibleMaintainer(assignee)).thenReturn(false);
        when(names.eligibleMaintainer(other)).thenReturn(true);
        when(names.administrator(any())).thenReturn(false);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(other), maintainer(assignee)));
        CourseMaintenanceItemEntity item = item("ASSIGNED", assignee);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.empty());
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2);

        workflow.reevaluateAfterEligibilityChange(courseId, assignee, false, now);
        workflow.reevaluateAfterEligibilityChange(courseId, assignee, false, now);

        assertThat(item.assigneeId).isNull();
        assertThat(item.disposition).isEqualTo("SHARED_POOL");
        assertThat(item.revision).isEqualTo(2);
        ArgumentCaptor<CourseMaintenanceEventEntity> event = ArgumentCaptor.forClass(CourseMaintenanceEventEntity.class);
        verify(repo, times(1)).persist(event.capture());
        assertThat(event.getValue().action).isEqualTo("ASSIGNEE_INELIGIBLE");
        ArgumentCaptor<NotificationIntent> intent = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(notifications, times(1)).register(intent.capture());
        assertThat(intent.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_POOL_AVAILABLE);
        assertThat(intent.getValue().recipientIds()).containsExactly(other);
    }

    @Test
    void repeatedEligibilityGainNotificationIsIgnored() {
        UUID account = UUID.randomUUID();
        when(names.eligibleMaintainer(account)).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(account)));
        CourseMaintenanceItemEntity item = item("ADMIN_PENDING", null);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2);
        List<CourseMaintenanceEventEntity> events = new ArrayList<>();
        doAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof CourseMaintenanceEventEntity event) {
                events.add(event);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.maintenanceEvents(item.id)).thenAnswer(invocation -> List.copyOf(events));

        workflow.reevaluateAfterEligibilityChange(courseId, account, true, now);
        workflow.reevaluateAfterEligibilityChange(courseId, account, true, now);

        assertThat(item.disposition).isEqualTo("SHARED_POOL");
        assertThat(item.revision).isEqualTo(2);
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.action).isEqualTo("RETURNED_TO_POOL");
            assertThat(event.actorType).isEqualTo("SYSTEM");
        });
        verify(repo, times(1)).persist(any());
        ArgumentCaptor<NotificationIntent> intent = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(notifications, times(1)).register(intent.capture());
        assertThat(intent.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_POOL_AVAILABLE);
        assertThat(intent.getValue().recipientIds()).containsExactly(account);
    }

    @Test
    void repeatedSharedPoolRecipientAddIsIgnored() {
        UUID account = UUID.randomUUID();
        when(names.eligibleMaintainer(account)).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(account)));
        CourseMaintenanceItemEntity item = item("SHARED_POOL", null);
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of(item));
        when(repo.nextMaintenanceSeq(item.id)).thenReturn(2);
        List<CourseMaintenanceEventEntity> events = new ArrayList<>();
        doAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof CourseMaintenanceEventEntity event) {
                events.add(event);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.maintenanceEvents(item.id)).thenAnswer(invocation -> List.copyOf(events));

        workflow.reevaluateAfterEligibilityChange(courseId, account, true, now);
        workflow.reevaluateAfterEligibilityChange(courseId, account, true, now);

        assertThat(item.revision).isEqualTo(2);
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.action).isEqualTo("POOL_RECIPIENT_ADDED");
            assertThat(event.targetAccountId).isEqualTo(account);
        });
        verify(repo, times(1)).persist(any());
        verify(notifications, times(1)).register(any());
    }

    private CourseMaintenanceItemEntity item(String disposition, UUID assigneeId) {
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

    private CourseMaintainerEntity maintainer(UUID accountId) {
        CourseMaintainerEntity entity = new CourseMaintainerEntity();
        entity.id = UUID.randomUUID();
        entity.courseId = courseId;
        entity.accountId = accountId;
        return entity;
    }

    private CourseMaintenanceTransferEntity transfer(UUID itemId, UUID from, UUID target) {
        CourseMaintenanceTransferEntity transfer = new CourseMaintenanceTransferEntity();
        transfer.id = UUID.randomUUID();
        transfer.itemId = itemId;
        transfer.fromAccountId = from;
        transfer.targetAccountId = target;
        transfer.status = "PENDING";
        transfer.requestedAt = now;
        return transfer;
    }
}
