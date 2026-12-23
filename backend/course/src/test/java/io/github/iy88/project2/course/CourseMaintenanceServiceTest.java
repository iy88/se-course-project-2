package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CourseMaintenanceServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final CourseMaintenanceService service = CourseTestSupport.maintenance(repo, names,
            mock(io.github.iy88.project2.contracts.course.MaterialPorts.class));
    private final UUID courseId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final CourseSupport.Actor maintainer =
            new CourseSupport.Actor(actorId, "TEACHER", false);
    private final CourseSupport.Actor admin =
            new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
    private final UUID itemId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(names.displayNames(anyCollection())).thenAnswer(invocation -> {
            Map<UUID, String> result = new java.util.HashMap<>();
            for (Object id : invocation.getArgument(0, java.util.Collection.class)) {
                result.put((UUID) id, "用户-" + id.toString().substring(0, 4));
            }
            return result;
        });
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.nextMaintenanceSeq(itemId)).thenReturn(1);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course()));
    }

    @Test
    void listGetAndHistoryApplyAuthorizationAndPaging() {
        CourseMaintenanceItemEntity item = item("OPEN", "SHARED_POOL", null);
        when(repo.maintenanceItems("OPEN", null, actorId, false, 0, 10)).thenReturn(List.of(item));
        when(repo.maintenanceCount("OPEN", null, actorId, false)).thenReturn(1L);
        when(repo.maintenanceItem(itemId, false)).thenReturn(Optional.of(item));
        when(repo.maintenanceEvents(itemId)).thenReturn(List.of(event(1), event(2), event(3)));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainerEntity(actorId)));
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);

        var page = service.list(maintainer, null, null, 1, 10);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).singleElement().satisfies(view -> {
            assertThat(view.courseName()).isEqualTo("课程");
            assertThat(view.allowedActions()).contains("CLAIM");
        });
        assertThat(service.get(maintainer, itemId).itemId()).isEqualTo(itemId);

        var history = service.history(maintainer, itemId, 1, 2);
        assertThat(history.total()).isEqualTo(3);
        assertThat(history.items()).hasSize(2);
        assertThat(history.items().getFirst().action()).isEqualTo("A1");

        when(repo.maintenanceItem(itemId, false)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(maintainer, itemId))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("MAINTENANCE_ITEM_NOT_FOUND"));
    }

    @Test
    void onlyTransferableDetailsExposeOtherMaintainersEmails() {
        UUID other = UUID.randomUUID();
        var candidate = new CourseViews.MaintenanceCandidate(other, "教师", "teacher@example.test");
        var item = item("OPEN", "ASSIGNED", actorId);
        when(repo.maintenanceItem(itemId, false)).thenReturn(Optional.of(item));
        when(repo.maintenanceItems("OPEN", null, actorId, false, 0, 10)).thenReturn(List.of(item));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainerEntity(actorId), maintainerEntity(other)));
        when(names.transferCandidates(List.of(other))).thenReturn(List.of(candidate));

        assertThat(service.list(maintainer, null, null, 1, 10).items().getFirst().transferCandidates()).isEmpty();
        assertThat(service.get(admin, itemId).transferCandidates()).isEmpty();
        org.mockito.Mockito.verify(names, never()).transferCandidates(anyCollection());
        assertThat(service.get(maintainer, itemId).transferCandidates()).containsExactly(candidate);
    }

    @Test
    void getAndHistoryRejectUnrelatedAccount() {
        CourseMaintenanceItemEntity item = item("OPEN", "SHARED_POOL", UUID.randomUUID());
        when(repo.maintenanceItem(itemId, false)).thenReturn(Optional.of(item));
        when(repo.isMaintainer(courseId, maintainer.accountId())).thenReturn(false);
        assertThatThrownBy(() -> service.get(maintainer, itemId))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        assertThatThrownBy(() -> service.history(maintainer, itemId, 1, 10))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
    }

    @Test
    void actValidatesClosedRevisionAndAction() {
        CourseMaintenanceItemEntity item = item("OPEN", "SHARED_POOL", null);
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        assertThatThrownBy(() -> service.act(maintainer, itemId, input("NOPE", 1)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_ACTION"));
        assertThatThrownBy(() -> service.act(maintainer, itemId, input("CLAIM", 99)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REVISION_CONFLICT"));
        item.status = "CLOSED";
        assertThatThrownBy(() -> service.act(admin, itemId, input("CLAIM", 1)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ITEM_CLOSED"));
    }

    @Test
    void claimSuccessAndConflicts() {
        CourseMaintenanceItemEntity item = item("OPEN", "SHARED_POOL", null);
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        var view = service.act(maintainer, itemId, input("CLAIM", 1));
        assertThat(view.assignee().accountId()).isEqualTo(actorId);
        assertThat(item.disposition).isEqualTo("ASSIGNED");
        assertThat(item.revision).isEqualTo(2);

        item.assigneeId = UUID.randomUUID();
        assertThatThrownBy(() -> service.act(maintainer, itemId, input("CLAIM", 2)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ITEM_ASSIGNED"));
        item.assigneeId = null;
        when(repo.isMaintainer(courseId, actorId)).thenReturn(false);
        assertThatThrownBy(() -> service.act(maintainer, itemId, input("CLAIM", 2)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
    }

    @Test
    void assignFallbackValidatesActorTargetEligibility() {
        CourseMaintenanceItemEntity item = item("OPEN", "ADMIN_PENDING", null);
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        UUID target = UUID.randomUUID();
        assertThatThrownBy(() -> service.act(maintainer, itemId,
                input("ASSIGN_FALLBACK", 1, target, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        assertThatThrownBy(() -> service.act(admin, itemId,
                input("ASSIGN_FALLBACK", 1, null, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_ACTION"));
        when(names.eligibleMaintainer(target)).thenReturn(false);
        assertThatThrownBy(() -> service.act(admin, itemId,
                input("ASSIGN_FALLBACK", 1, target, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ASSIGNEE_NOT_ELIGIBLE"));
        when(names.eligibleMaintainer(target)).thenReturn(true);
        var view = service.act(admin, itemId, input("ASSIGN_FALLBACK", 1, target, null, null));
        assertThat(view.assignee().accountId()).isEqualTo(target);
        assertThat(item.assigneeId).isEqualTo(target);
    }

    @Test
    void requestTransferValidatesAndCreatesPendingTransfer() {
        UUID target = UUID.randomUUID();
        CourseMaintenanceItemEntity item = item("OPEN", "ASSIGNED", actorId);
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        assertThatThrownBy(() -> service.act(admin, itemId,
                input("REQUEST_TRANSFER", 1, target, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        assertThatThrownBy(() -> service.act(maintainer, itemId,
                input("REQUEST_TRANSFER", 1, actorId, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_ACTION"));
        when(repo.isMaintainer(courseId, target)).thenReturn(false);
        assertThatThrownBy(() -> service.act(maintainer, itemId,
                input("REQUEST_TRANSFER", 1, target, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("TARGET_NOT_MAINTAINER"));
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        CourseMaintenanceTransferEntity pending = transfer(itemId, actorId, target, "PENDING");
        when(repo.pendingTransfer(itemId)).thenReturn(Optional.of(pending));
        assertThatThrownBy(() -> service.act(maintainer, itemId,
                input("REQUEST_TRANSFER", 1, target, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("TRANSFER_EXISTS"));
        when(repo.pendingTransfer(itemId)).thenReturn(Optional.empty(), Optional.of(pending));
        var view = service.act(maintainer, itemId, input("REQUEST_TRANSFER", 1, target, null, null));
        assertThat(view.pendingTransfer()).isNotNull();
    }

    @Test
    void resolveTransferHandlesAcceptRejectAndWithdraw() {
        CourseMaintenanceItemEntity item = item("OPEN", "ASSIGNED", actorId);
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        UUID target = UUID.randomUUID();
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        CourseMaintenanceTransferEntity transfer = transfer(itemId, actorId, target, "PENDING");
        when(repo.transfer(transfer.id)).thenReturn(Optional.of(transfer));
        assertThatThrownBy(() -> service.act(maintainer, itemId,
                input("ACCEPT_TRANSFER", 1, null, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_ACTION"));
        assertThatThrownBy(() -> service.act(maintainer, itemId,
                input("ACCEPT_TRANSFER", 1, null, transfer.id, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        var accepted = service.act(new CourseSupport.Actor(target, "TEACHER", false), itemId,
                input("ACCEPT_TRANSFER", 1, null, transfer.id, null));
        assertThat(accepted.assignee().accountId()).isEqualTo(target);
        assertThat(transfer.status).isEqualTo("ACCEPTED");

        CourseMaintenanceTransferEntity reject = transfer(itemId, actorId, target, "PENDING");
        item.assigneeId = actorId;
        item.disposition = "ASSIGNED";
        when(repo.transfer(reject.id)).thenReturn(Optional.of(reject));
        assertThatThrownBy(() -> service.act(new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false), itemId,
                input("REJECT_TRANSFER", 2, null, reject.id, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        service.act(new CourseSupport.Actor(target, "TEACHER", false), itemId,
                input("REJECT_TRANSFER", 2, null, reject.id, null));
        assertThat(reject.status).isEqualTo("REJECTED");

        CourseMaintenanceTransferEntity withdraw = transfer(itemId, actorId, target, "PENDING");
        when(repo.transfer(withdraw.id)).thenReturn(Optional.of(withdraw));
        service.act(maintainer, itemId, input("WITHDRAW_TRANSFER", 3, null, withdraw.id, null));
        assertThat(withdraw.status).isEqualTo("WITHDRAWN");

        when(repo.transfer(reject.id)).thenReturn(Optional.of(transfer(itemId, actorId, target, "ACCEPTED")));
        assertThatThrownBy(() -> service.act(admin, itemId,
                input("WITHDRAW_TRANSFER", 4, null, reject.id, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("TRANSFER_NOT_PENDING"));
    }

    @Test
    void returnProgressAndCompleteFollowAssigneeRules() {
        CourseMaintenanceItemEntity item = item("OPEN", "ASSIGNED", actorId);
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        CourseMaintenanceTransferEntity pending = transfer(itemId, actorId, UUID.randomUUID(), "PENDING");
        when(repo.pendingTransfer(itemId)).thenReturn(Optional.of(pending));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainerEntity(actorId)));
        var returned = service.act(maintainer, itemId, input("RETURN_TO_POOL", 1));
        assertThat(returned.disposition()).isEqualTo("SHARED_POOL");
        assertThat(pending.status).isEqualTo("AUTO_CLOSED");
        assertThat(pending.closeReason).isEqualTo("ASSIGNEE_CHANGED");

        when(repo.maintainers(courseId)).thenReturn(List.of());
        item.assigneeId = actorId;
        item.disposition = "ASSIGNED";
        assertThat(service.act(maintainer, itemId, input("RETURN_TO_POOL", 2)).disposition())
                .isEqualTo("ADMIN_PENDING");
        item.assigneeId = null;
        assertThatThrownBy(() -> service.act(maintainer, itemId, input("RETURN_TO_POOL", 3)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));

        item.assigneeId = actorId;
        assertThatThrownBy(() -> service.act(maintainer, itemId,
                input("UPDATE_PROGRESS", 3)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_ACTION"));
        var updated = service.act(maintainer, itemId, input("UPDATE_PROGRESS", 3, null, null, "  进展  "));
        assertThat(updated.progress()).isEqualTo("进展");
        assertThatThrownBy(() -> service.act(maintainer, itemId, input("COMPLETE", 4)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_ACTION"));
        var complete = service.act(maintainer, itemId, input("COMPLETE", 4, null, null, null, "  完成  "));
        assertThat(complete.status()).isEqualTo("CLOSED");
        assertThat(complete.conclusion()).isEqualTo("完成");
        assertThat(complete.allowedActions()).isEmpty();
    }

    @Test
    void allowedActionsCoverPoolTransferAndAssigneeViews() {
        CourseMaintenanceItemEntity item = item("OPEN", "SHARED_POOL", null);
        when(repo.maintenanceItem(itemId, false)).thenReturn(Optional.of(item));
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        assertThat(service.get(admin, itemId).allowedActions()).containsExactly("CLAIM");
        assertThat(service.get(maintainer, itemId).allowedActions()).containsExactly("CLAIM");

        UUID target = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        when(repo.isMaintainer(courseId, other)).thenReturn(true);
        item.assigneeId = actorId;
        item.disposition = "ASSIGNED";
        CourseMaintenanceTransferEntity pending = transfer(itemId, actorId, target, "PENDING");
        when(repo.pendingTransfer(itemId)).thenReturn(Optional.of(pending));
        assertThat(service.get(new CourseSupport.Actor(target, "TEACHER", false), itemId).allowedActions())
                .contains("ACCEPT_TRANSFER", "REJECT_TRANSFER");
        assertThat(service.get(maintainer, itemId).allowedActions())
                .contains("WITHDRAW_TRANSFER", "RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE");
        when(repo.pendingTransfer(itemId)).thenReturn(Optional.empty());
        assertThat(service.get(new CourseSupport.Actor(other, "TEACHER", false), itemId).allowedActions())
                .doesNotContain("REQUEST_TRANSFER");
        assertThat(service.get(maintainer, itemId).allowedActions()).contains("REQUEST_TRANSFER");

        item.status = "CLOSED";
        assertThat(service.get(admin, itemId).allowedActions()).isEmpty();
    }

    @Test
    void administratorVisibilityCannotSubstituteForAssigneeOrTransferTarget() {
        CourseMaintenanceItemEntity item = item("OPEN", "ASSIGNED", actorId);
        when(repo.maintenanceItem(itemId, false)).thenReturn(Optional.of(item));
        when(repo.isMaintainer(courseId, actorId)).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainerEntity(actorId)));
        when(repo.pendingTransfer(itemId)).thenReturn(Optional.empty());

        assertThat(service.get(admin, itemId).allowedActions()).isEmpty();
        assertThatThrownBy(() -> service.act(admin, itemId, input("RETURN_TO_POOL", 1)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        assertThatThrownBy(() -> service.act(admin, itemId,
                input("UPDATE_PROGRESS", 1, null, null, "进展")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        assertThatThrownBy(() -> service.act(admin, itemId,
                input("COMPLETE", 1, null, null, null, "完成")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        UUID target = UUID.randomUUID();
        CourseMaintenanceTransferEntity pending = transfer(itemId, actorId, admin.accountId(), "PENDING");
        when(repo.pendingTransfer(itemId)).thenReturn(Optional.of(pending));
        when(repo.transfer(pending.id)).thenReturn(Optional.of(pending));
        when(repo.isMaintainer(courseId, admin.accountId())).thenReturn(false);
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        assertThat(service.get(admin, itemId).allowedActions()).isEmpty();
        assertThat(service.get(new CourseSupport.Actor(target, "TEACHER", false), itemId).allowedActions())
                .doesNotContain("ACCEPT_TRANSFER", "REJECT_TRANSFER", "WITHDRAW_TRANSFER");
        assertThatThrownBy(() -> service.act(admin, itemId,
                input("ACCEPT_TRANSFER", 1, null, pending.id, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        assertThat(item.assigneeId).isEqualTo(actorId);
        assertThat(pending.status).isEqualTo("PENDING");
    }

    @Test
    void previousTransferIdCannotResolveTheCurrentPendingInvite() {
        CourseMaintenanceItemEntity item = item("OPEN", "ASSIGNED", actorId);
        UUID target = UUID.randomUUID();
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        when(repo.isMaintainer(courseId, target)).thenReturn(true);
        CourseMaintenanceTransferEntity previous = transfer(itemId, actorId, target, "WITHDRAWN");
        CourseMaintenanceTransferEntity current = transfer(itemId, actorId, target, "PENDING");
        when(repo.transfer(previous.id)).thenReturn(Optional.of(previous));
        when(repo.transfer(current.id)).thenReturn(Optional.of(current));

        assertThatThrownBy(() -> service.act(new CourseSupport.Actor(target, "TEACHER", false), itemId,
                input("ACCEPT_TRANSFER", 1, null, previous.id, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("TRANSFER_NOT_PENDING"));
        assertThat(current.status).isEqualTo("PENDING");
        assertThat(item.assigneeId).isEqualTo(actorId);

        CourseMaintenanceTransferEntity stalePending = transfer(itemId, UUID.randomUUID(), target, "PENDING");
        when(repo.transfer(stalePending.id)).thenReturn(Optional.of(stalePending));
        assertThatThrownBy(() -> service.act(new CourseSupport.Actor(target, "TEACHER", false), itemId,
                input("ACCEPT_TRANSFER", 1, null, stalePending.id, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("TRANSFER_NOT_PENDING"));
        assertThat(item.assigneeId).isEqualTo(actorId);
    }

    @Test
    void claimRequiresAdministratorForAdministratorFallbackQueue() {
        CourseMaintenanceItemEntity item = item("OPEN", "ADMIN_PENDING", null);
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));

        assertThatThrownBy(() -> service.act(maintainer, itemId, input("CLAIM", 1)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FORBIDDEN"));
        var claimed = service.act(admin, itemId, input("CLAIM", 1));
        assertThat(claimed.assignee().accountId()).isEqualTo(admin.accountId());
    }

    private CourseMaintenanceItemEntity item(String status, String disposition, UUID assignee) {
        CourseMaintenanceItemEntity item = new CourseMaintenanceItemEntity();
        item.id = itemId;
        item.courseId = courseId;
        item.sourceReviewRequestId = UUID.randomUUID();
        item.requirement = "补充内容";
        item.status = status;
        item.disposition = disposition;
        item.assigneeId = assignee;
        item.revision = 1;
        item.createdAt = Instant.now();
        item.updatedAt = Instant.now();
        when(repo.maintenanceItem(itemId, true)).thenReturn(Optional.of(item));
        return item;
    }

    private CourseEntity course() {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "课程";
        return course;
    }

    private CourseMaintenanceEventEntity event(int seq) {
        CourseMaintenanceEventEntity event = new CourseMaintenanceEventEntity();
        event.id = UUID.randomUUID();
        event.itemId = itemId;
        event.seq = seq;
        event.occurredAt = Instant.now();
        event.actorType = "ACCOUNT";
        event.actorId = actorId;
        event.action = "A" + seq;
        event.fromAssigneeId = actorId;
        event.toAssigneeId = actorId;
        event.transferId = UUID.randomUUID();
        event.targetAccountId = actorId;
        event.reason = "r";
        return event;
    }

    private CourseMaintenanceTransferEntity transfer(UUID itemId, UUID from, UUID target, String status) {
        CourseMaintenanceTransferEntity transfer = new CourseMaintenanceTransferEntity();
        transfer.id = UUID.randomUUID();
        transfer.itemId = itemId;
        transfer.fromAccountId = from;
        transfer.targetAccountId = target;
        transfer.status = status;
        transfer.requestedAt = Instant.now();
        return transfer;
    }

    private CourseMaintainerEntity maintainerEntity(UUID accountId) {
        CourseMaintainerEntity entity = new CourseMaintainerEntity();
        entity.id = UUID.randomUUID();
        entity.courseId = courseId;
        entity.accountId = accountId;
        return entity;
    }

    private CourseMaintenanceService.ActionInput input(String action, long revision) {
        return new CourseMaintenanceService.ActionInput(action, revision, null, null, null, null);
    }

    private CourseMaintenanceService.ActionInput input(String action, long revision, UUID target, UUID transferId,
            String progress) {
        return new CourseMaintenanceService.ActionInput(action, revision, target, transferId, progress, null);
    }

    private CourseMaintenanceService.ActionInput input(String action, long revision, UUID target, UUID transferId,
            String progress, String conclusion) {
        return new CourseMaintenanceService.ActionInput(action, revision, target, transferId, progress, conclusion);
    }
}
