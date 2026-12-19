package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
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

class CourseMaintenanceActionNotificationsTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final NotificationRegistration registration = mock(NotificationRegistration.class);
    private final ActiveAdministratorReader readers = mock(ActiveAdministratorReader.class);
    private final UUID courseId = UUID.randomUUID();
    private final UUID admin = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-04T12:00:00Z");
    private final CourseMaintenanceWorkflow workflow =
            CourseTestSupport.workflow(repo, names, registration, readers);
    private final CourseMaintenanceService service =
            new CourseMaintenanceService(repo, names, mock(MaterialPorts.class), workflow);

    @BeforeEach
    void setUp() {
        when(names.displayNames(anyCollection())).thenReturn(Map.of());
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(names.administrator(any())).thenReturn(false);
        when(readers.listActiveAdministratorIds()).thenReturn(Set.of(admin));
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "课程";
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, actor)).thenReturn(true);
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(courseId, actor),
                maintainer(courseId, target)));
    }

    @Test
    void createdItemMergesAdministratorsAndQualifiedMaintainersWithoutDuplicates() {
        UUID maintainer = UUID.randomUUID();
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(courseId, maintainer),
                maintainer(courseId, admin)));
        when(readers.listActiveAdministratorIds()).thenReturn(Set.of(admin));
        CourseMaintenanceItemEntity item = item("SHARED_POOL", null);
        CourseMaintenanceEventEntity event = event(item.id, 1, "CREATED");

        workflow.notifyCreated(item, event, "SHARED_POOL");

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        NotificationIntent intent = captor.getValue();
        assertThat(intent.eventType()).isEqualTo(NotificationEvents.COURSE_POOL_AVAILABLE);
        assertThat(intent.recipientIds()).containsExactlyInAnyOrder(admin, maintainer);
        assertThat(intent.eventKey()).isEqualTo("history:1");
    }

    @Test
    void claimNotifiesAdministratorsAndAssignee() {
        CourseMaintenanceItemEntity item = item("SHARED_POOL", null);
        stubAct(item, 2);
        when(repo.isMaintainer(courseId, actor)).thenReturn(true);

        service.act(actor(), item.id, input("CLAIM", 1, null, null, null, null));

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        assertThat(captor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_CLAIMED);
        assertThat(captor.getValue().eventKey()).isEqualTo("history:2");
        assertThat(captor.getValue().recipientIds()).containsExactlyInAnyOrder(admin, actor);
        assertThat(captor.getValue().transferId()).isNull();
        assertThat(item.assigneeId).isEqualTo(actor);
    }

    @Test
    void transferAcceptanceAndRejectionNotifyVisibleParticipantsWithoutTransferId() {
        CourseMaintenanceItemEntity accepted = item("ASSIGNED", actor);
        CourseMaintenanceTransferEntity acceptTransfer = transfer(accepted.id, actor, target);
        stubAct(accepted, 2);
        when(repo.transfer(acceptTransfer.id)).thenReturn(Optional.of(acceptTransfer));
        when(repo.maintenanceItem(accepted.id, true)).thenReturn(Optional.of(accepted));

        service.act(new CourseSupport.Actor(target, "TEACHER", false), accepted.id,
                input("ACCEPT_TRANSFER", 1, null, acceptTransfer.id, null, null));

        ArgumentCaptor<NotificationIntent> acceptCaptor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(acceptCaptor.capture());
        assertThat(acceptCaptor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_RESOLVED);
        assertThat(acceptCaptor.getValue().eventKey()).isEqualTo("history:2");
        assertThat(acceptCaptor.getValue().recipientIds()).containsExactlyInAnyOrder(admin, actor, target);
        assertThat(acceptCaptor.getValue().transferId()).isNull();
        assertThat(accepted.assigneeId).isEqualTo(target);

        NotificationRegistration rejectRegistration = mock(NotificationRegistration.class);
        CourseMaintenanceItemEntity rejected = item("ASSIGNED", actor);
        CourseMaintenanceTransferEntity rejectTransfer = transfer(rejected.id, actor, target);
        when(readers.listActiveAdministratorIds()).thenReturn(Set.of(admin));
        CourseMaintenanceService rejectService = new CourseMaintenanceService(repo, names,
                mock(MaterialPorts.class), CourseTestSupport.workflow(repo, names, rejectRegistration, readers));
        when(repo.maintenanceItem(rejected.id, true)).thenReturn(Optional.of(rejected));
        when(repo.pendingTransfer(rejected.id)).thenReturn(Optional.empty());
        when(repo.transfer(rejectTransfer.id)).thenReturn(Optional.of(rejectTransfer));
        when(repo.nextMaintenanceSeq(rejected.id)).thenReturn(2);

        rejectService.act(new CourseSupport.Actor(target, "TEACHER", false), rejected.id,
                input("REJECT_TRANSFER", 1, null, rejectTransfer.id, null, null));

        ArgumentCaptor<NotificationIntent> rejectCaptor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(rejectRegistration).register(rejectCaptor.capture());
        assertThat(rejectCaptor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_RESOLVED);
        assertThat(rejectCaptor.getValue().recipientIds()).containsExactlyInAnyOrder(admin, actor, target);
        assertThat(rejected.assigneeId).isEqualTo(actor);
    }

    @Test
    void withdrawAndAutoCloseNotifyIndependentHistoryEventsOnce() {
        CourseMaintenanceItemEntity withdrawn = item("ASSIGNED", actor);
        CourseMaintenanceTransferEntity pending = transfer(withdrawn.id, actor, target);
        stubAct(withdrawn, 2);
        when(repo.transfer(pending.id)).thenReturn(Optional.of(pending));
        when(repo.maintenanceItem(withdrawn.id, true)).thenReturn(Optional.of(withdrawn));

        service.act(actor(), withdrawn.id, input("WITHDRAW_TRANSFER", 1, null, pending.id, null, null));

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        assertThat(captor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_RESOLVED);
        assertThat(captor.getValue().recipientIds()).containsExactlyInAnyOrder(admin, actor, target);
        assertThat(pending.status).isEqualTo("WITHDRAWN");

        NotificationRegistration autoCloseRegistration = mock(NotificationRegistration.class);
        CourseMaintenanceItemEntity returning = item("ASSIGNED", actor);
        CourseMaintenanceTransferEntity autoClosed = transfer(returning.id, actor, target);
        when(repo.maintenanceItem(returning.id, true)).thenReturn(Optional.of(returning));
        when(repo.pendingTransfer(returning.id)).thenReturn(Optional.of(autoClosed));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(courseId, actor),
                maintainer(courseId, target)));
        when(repo.nextMaintenanceSeq(returning.id)).thenReturn(2, 3);
        CourseMaintenanceService autoCloseService = new CourseMaintenanceService(repo, names,
                mock(MaterialPorts.class),
                CourseTestSupport.workflow(repo, names, autoCloseRegistration, readers));

        autoCloseService.act(actor(), returning.id, input("RETURN_TO_POOL", 1, null, null, null, null));

        ArgumentCaptor<NotificationIntent> autoCaptor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(autoCloseRegistration, times(2)).register(autoCaptor.capture());
        assertThat(autoCaptor.getAllValues().get(0).eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_RESOLVED);
        assertThat(autoCaptor.getAllValues().get(0).eventKey()).isEqualTo("history:2");
        assertThat(autoCaptor.getAllValues().get(0).recipientIds()).containsExactlyInAnyOrder(admin, actor, target);
        assertThat(autoCaptor.getAllValues().get(1).eventType()).isEqualTo(NotificationEvents.COURSE_POOL_AVAILABLE);
        assertThat(autoCaptor.getAllValues().get(1).eventKey()).isEqualTo("history:3");
        assertThat(autoClosed.status).isEqualTo("AUTO_CLOSED");
    }

    @Test
    void progressNotifiesOnlyWhenValueChangesWhilePreservingHistoryRevision() {
        CourseMaintenanceItemEntity item = item("ASSIGNED", actor);
        item.progress = "initial";
        stubAct(item, 2, 3);
        List<CourseMaintenanceEventEntity> events = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof CourseMaintenanceEventEntity event) {
                events.add(event);
            }
            return null;
        }).when(repo).persist(any(CourseMaintenanceEventEntity.class));

        service.act(actor(), item.id, input("UPDATE_PROGRESS", 1, null, null, "updated", null));
        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        assertThat(captor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_PROGRESS_UPDATED);
        assertThat(captor.getValue().eventKey()).isEqualTo("history:2");
        assertThat(captor.getValue().recipientIds()).containsExactlyInAnyOrder(admin, actor);

        service.act(actor(), item.id, input("UPDATE_PROGRESS", 2, null, null, "updated", null));
        verify(registration, times(1)).register(any());
        assertThat(events).extracting(event -> event.action).containsExactly("PROGRESS_UPDATED", "PROGRESS_UPDATED");
        assertThat(events).extracting(event -> event.seq).containsExactly(2, 3);
        assertThat(item.progress).isEqualTo("updated");
        assertThat(item.revision).isEqualTo(3);
    }

    @Test
    void completionNotifiesAdministratorsAndVisibleResponsibleTeacher() {
        CourseMaintenanceItemEntity item = item("ASSIGNED", actor);
        stubAct(item, 2);

        service.act(actor(), item.id, input("COMPLETE", 1, null, null, null, "已完成"));

        ArgumentCaptor<NotificationIntent> captor = ArgumentCaptor.forClass(NotificationIntent.class);
        verify(registration).register(captor.capture());
        assertThat(captor.getValue().eventType()).isEqualTo(NotificationEvents.COURSE_COMPLETED);
        assertThat(captor.getValue().eventKey()).isEqualTo("history:2");
        assertThat(captor.getValue().recipientIds()).containsExactlyInAnyOrder(admin, actor);
        assertThat(captor.getValue().transferId()).isNull();
        assertThat(item.status).isEqualTo("CLOSED");
    }

    private void stubAct(CourseMaintenanceItemEntity item, int... seqs) {
        when(repo.maintenanceItem(item.id, true)).thenReturn(Optional.of(item));
        when(repo.pendingTransfer(item.id)).thenReturn(Optional.empty());
        Integer[] values = new Integer[seqs.length];
        for (int index = 0; index < seqs.length; index++) {
            values[index] = seqs[index];
        }
        Integer first = values[0];
        Integer[] rest = java.util.Arrays.copyOfRange(values, 1, values.length);
        var stub = when(repo.nextMaintenanceSeq(item.id)).thenReturn(first);
        for (Integer value : rest) {
            stub = stub.thenReturn(value);
        }
    }

    private CourseSupport.Actor actor() {
        return new CourseSupport.Actor(actor, "TEACHER", false);
    }

    private CourseMaintenanceService.ActionInput input(String action, long revision, UUID targetAccountId,
            UUID transferId, String progress, String conclusion) {
        return new CourseMaintenanceService.ActionInput(action, revision, targetAccountId, transferId, progress,
                conclusion);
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

    private CourseMaintenanceTransferEntity transfer(UUID itemId, UUID from, UUID to) {
        CourseMaintenanceTransferEntity transfer = new CourseMaintenanceTransferEntity();
        transfer.id = UUID.randomUUID();
        transfer.itemId = itemId;
        transfer.fromAccountId = from;
        transfer.targetAccountId = to;
        transfer.status = "PENDING";
        transfer.requestedAt = now;
        return transfer;
    }

    private CourseMaintenanceEventEntity event(UUID itemId, int seq, String action) {
        CourseMaintenanceEventEntity event = new CourseMaintenanceEventEntity();
        event.id = UUID.randomUUID();
        event.itemId = itemId;
        event.seq = seq;
        event.action = action;
        event.occurredAt = now;
        return event;
    }

    private CourseMaintainerEntity maintainer(UUID course, UUID account) {
        CourseMaintainerEntity maintainer = new CourseMaintainerEntity();
        maintainer.id = UUID.randomUUID();
        maintainer.courseId = course;
        maintainer.accountId = account;
        return maintainer;
    }
}
