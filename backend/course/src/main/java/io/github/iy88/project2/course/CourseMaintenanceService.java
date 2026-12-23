package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.notification.NotificationEvents;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C-16 to C-18 maintenance items with the V8 transfer and history tables. */
@Service
public class CourseMaintenanceService extends CourseSupport {
    private final CourseMaintenanceWorkflow workflow;

    public CourseMaintenanceService(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials,
            CourseMaintenanceWorkflow workflow) {
        super(repo, accountNames, materials);
        this.workflow = workflow;
    }

    public record ActionInput(String action, long expectedRevision, UUID targetAccountId, UUID transferId,
            String progress, String conclusion) { }

    /** Recomputes all open maintenance items touched by an account eligibility change. */
    @Transactional
    public void reevaluateAccountEligibility(UUID accountId, Instant now) {
        if (accountId == null) {
            return;
        }
        TreeSet<UUID> courseIds = new TreeSet<>();
        for (CourseMaintainerEntity maintainer : repo.maintainersForAccount(accountId)) {
            courseIds.add(maintainer.courseId);
        }
        courseIds.addAll(repo.openMaintenanceCourseIdsForAccount(accountId));
        boolean eligible = workflow.isEligibleAccount(accountId);
        for (UUID courseId : courseIds) {
            // Lock in ascending id order so concurrent eligibility changes cannot cross-lock.
            repo.course(courseId, true);
            workflow.reevaluateAfterEligibilityChange(courseId, accountId, eligible, now);
        }
        repo.flush();
    }

    /** Lists courses whose current maintainer, assignee or pending transfer involves the account. */
    @Transactional(readOnly = true)
    public List<UUID> identityChangeCourseIds(UUID accountId) {
        if (accountId == null) {
            return List.of();
        }
        TreeSet<UUID> courseIds = new TreeSet<>();
        for (CourseMaintainerEntity maintainer : repo.maintainersForAccount(accountId)) {
            courseIds.add(maintainer.courseId);
        }
        courseIds.addAll(repo.openMaintenanceCourseIdsForAccount(accountId));
        return List.copyOf(courseIds);
    }

    /**
     * Re-checks one course under its owning row lock. Current relationship and account state are
     * read inside the caller's object transaction so delayed deliveries converge current facts.
     */
    @Transactional
    public boolean reevaluateIdentityChangeCourse(UUID courseId, UUID accountId, String changeType, Instant occurredAt) {
        if (courseId == null || accountId == null || repo.course(courseId, true).isEmpty()) {
            return false;
        }
        if (!repo.identityChangeAffectsCourse(courseId, accountId)) {
            return false;
        }
        workflow.reevaluateAfterIdentityChange(courseId, accountId, changeType,
                occurredAt == null ? Instant.now() : occurredAt);
        repo.flush();
        return true;
    }

    @Transactional(readOnly = true)
    public CourseViews.MaintenancePage list(Actor actor, String status, String disposition, int page, int size) {
        if (!actor.admin() && !workflow.isEligibleAccount(actor.accountId())) {
            throw CourseFailure.forbidden();
        }
        String effectiveStatus = status == null ? OPEN : status;
        List<CourseMaintenanceItemEntity> rows = repo.maintenanceItems(effectiveStatus, disposition,
                actor.accountId(), actor.admin(), Math.toIntExact(pageOffset(page, size)), size);
        long total = repo.maintenanceCount(effectiveStatus, disposition, actor.accountId(), actor.admin());
        List<CourseViews.MaintenanceItem> items = new ArrayList<>();
        for (CourseMaintenanceItemEntity row : rows) {
            items.add(view(row, actor, false));
        }
        return new CourseViews.MaintenancePage(items, page, size, total);
    }

    @Transactional(readOnly = true)
    public CourseViews.MaintenanceItem get(Actor actor, UUID itemId) {
        CourseMaintenanceItemEntity item = repo.maintenanceItem(itemId, false).orElseThrow(() ->
                CourseFailure.notFound("MAINTENANCE_ITEM_NOT_FOUND", "Maintenance item not found."));
        authorize(item, actor);
        return view(item, actor, true);
    }

    @Transactional
    public CourseViews.MaintenanceItem act(Actor actor, UUID itemId, ActionInput input) {
        return act(actor, itemId, UUID.randomUUID().toString(), input);
    }

    @Transactional
    public CourseViews.MaintenanceItem act(Actor actor, UUID itemId, String idempotencyKey, ActionInput input) {
        String key = CourseMaintenanceCommandReceipts.requireKey(idempotencyKey);
        repo.lockMaintenanceCourse(itemId);
        CourseMaintenanceItemEntity item = repo.maintenanceItem(itemId, true).orElseThrow(() ->
                CourseFailure.notFound("MAINTENANCE_ITEM_NOT_FOUND", "Maintenance item not found."));
        authorize(item, actor);
        if (input == null) {
            throw CourseFailure.badRequest("INVALID_ACTION", "Unsupported maintenance action.");
        }
        String fingerprint = CourseMaintenanceCommandReceipts.fingerprint(itemId, actor.accountId(), input);
        var receipt = repo.maintenanceCommandReceipt(itemId, actor.accountId(), key);
        if (receipt.isPresent()) {
            requireMatchingReceipt(receipt.get(), fingerprint);
            return view(item, actor, true);
        }
        if (!OPEN.equals(item.status)) {
            throw CourseFailure.conflict("ITEM_CLOSED", "The maintenance item is closed.");
        }
        if (input.expectedRevision() != item.revision) {
            throw CourseFailure.conflict("REVISION_CONFLICT", "The maintenance item changed; reload.",
                    java.util.Map.of("revision", item.revision));
        }
        String action = input.action() == null ? "" : input.action();
        Instant now = Instant.now();
        switch (action) {
            case "CLAIM" -> claim(actor, item, now);
            case "ASSIGN_FALLBACK" -> assign(actor, item, input.targetAccountId(), now);
            case "REQUEST_TRANSFER" -> requestTransfer(actor, item, input.targetAccountId(), now);
            case "ACCEPT_TRANSFER" -> resolveTransfer(actor, item, input.transferId(), "ACCEPTED", now);
            case "REJECT_TRANSFER" -> resolveTransfer(actor, item, input.transferId(), "REJECTED", now);
            case "WITHDRAW_TRANSFER" -> resolveTransfer(actor, item, input.transferId(), "WITHDRAWN", now);
            case "RETURN_TO_POOL" -> returnToPool(actor, item, now);
            case "UPDATE_PROGRESS" -> updateProgress(actor, item, input.progress(), now);
            case "COMPLETE" -> complete(actor, item, input.conclusion(), now);
            default -> throw CourseFailure.badRequest("INVALID_ACTION", "Unsupported maintenance action.");
        }
        item.updatedAt = now;
        item.revision++;
        CourseMaintenanceCommandReceiptEntity saved = new CourseMaintenanceCommandReceiptEntity();
        saved.id = UUID.randomUUID();
        saved.itemId = item.id;
        saved.actorId = actor.accountId();
        saved.idempotencyKey = key;
        saved.operation = CourseMaintenanceCommandReceipts.OPERATION;
        saved.payloadFingerprint = fingerprint;
        saved.createdAt = now;
        repo.persist(saved);
        repo.flush();
        return view(item, actor, true);
    }

    private void requireMatchingReceipt(CourseMaintenanceCommandReceiptEntity receipt, String fingerprint) {
        if (!CourseMaintenanceCommandReceipts.OPERATION.equals(receipt.operation)
                || !fingerprint.equals(receipt.payloadFingerprint)) {
            throw CourseFailure.conflict("IDEMPOTENCY_CONFLICT",
                    "The idempotency key was used for a different maintenance command.");
        }
    }

    @Transactional(readOnly = true)
    public CourseViews.MaintenanceHistoryPage history(Actor actor, UUID itemId, int page, int size) {
        CourseMaintenanceItemEntity item = repo.maintenanceItem(itemId, false).orElseThrow(() ->
                CourseFailure.notFound("MAINTENANCE_ITEM_NOT_FOUND", "Maintenance item not found."));
        authorize(item, actor);
        List<CourseMaintenanceEventEntity> all = repo.maintenanceEvents(itemId);
        int from = Math.toIntExact(Math.min(pageOffset(page, size), all.size()));
        int to = Math.min(from + size, all.size());
        List<CourseViews.MaintenanceEvent> items = all.subList(from, to).stream()
                .map(this::eventView).toList();
        return new CourseViews.MaintenanceHistoryPage(items, page, size, all.size());
    }

    private void claim(Actor actor, CourseMaintenanceItemEntity item, Instant now) {
        if (item.assigneeId != null) {
            throw CourseFailure.conflict("ITEM_ASSIGNED", "The item already has an assignee.");
        }
        if ("ADMIN_PENDING".equals(item.disposition)) {
            if (!actor.admin()) {
                throw CourseFailure.forbidden();
            }
        } else if ("SHARED_POOL".equals(item.disposition)) {
            if (!actor.admin() && (!repo.isMaintainer(item.courseId, actor.accountId())
                    || !workflow.isEligibleAccount(actor.accountId()))) {
                throw CourseFailure.forbidden();
            }
        } else {
            throw CourseFailure.conflict("INVALID_ASSIGNMENT_STATE", "The item cannot be claimed in this state.");
        }
        item.disposition = "ASSIGNED";
        item.assigneeId = actor.accountId();
        CourseMaintenanceEventEntity event = event(item, "CLAIMED", actor, null, actor.accountId(), null, null,
                null, null, null, now);
        workflow.notifyItemEvent(item, event, NotificationEvents.COURSE_CLAIMED, actor.accountId(), actor.admin(),
                actor.accountId());
    }

    private void assign(Actor actor, CourseMaintenanceItemEntity item, UUID targetAccountId, Instant now) {
        if (!actor.admin()) {
            throw CourseFailure.forbidden();
        }
        if (item.assigneeId != null) {
            throw CourseFailure.conflict("ITEM_ASSIGNED", "The item already has an assignee.");
        }
        if (!"ADMIN_PENDING".equals(item.disposition)) {
            throw CourseFailure.conflict("INVALID_ASSIGNMENT_STATE",
                    "Only an administrator fallback item can be assigned directly.");
        }
        if (targetAccountId == null) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A target account is required.");
        }
        if (!eligibleMaintainer(targetAccountId)) {
            throw CourseFailure.badRequest("ASSIGNEE_NOT_ELIGIBLE", "The target account cannot maintain courses.");
        }
        boolean added = workflow.ensureMaintainer(item.courseId, targetAccountId, actor, now);
        item.disposition = "ASSIGNED";
        item.assigneeId = targetAccountId;
        CourseMaintenanceEventEntity event = event(item, "ADMIN_ASSIGNED", actor, null, targetAccountId, null,
                targetAccountId, null, null, null, now);
        workflow.notifyAssigned(item, event, targetAccountId);
        if (added) {
            workflow.reevaluateAfterMaintainerChange(item.courseId, actor, Set.of(targetAccountId), Set.of(), now);
        }
    }

    private void requestTransfer(Actor actor, CourseMaintenanceItemEntity item, UUID targetAccountId, Instant now) {
        if (!canActAsAssignee(actor, item)) {
            throw CourseFailure.forbidden();
        }
        if (targetAccountId == null || targetAccountId.equals(actor.accountId())) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A different target account is required.");
        }
        if (!repo.isMaintainer(item.courseId, targetAccountId)) {
            throw CourseFailure.badRequest("TARGET_NOT_MAINTAINER", "The target account is not a current maintainer.");
        }
        if (!eligibleMaintainer(targetAccountId)) {
            throw CourseFailure.badRequest("TARGET_NOT_MAINTAINER", "The target account is not a current maintainer.");
        }
        if (repo.pendingTransfer(item.id).isPresent()) {
            throw CourseFailure.conflict("TRANSFER_EXISTS", "A transfer is already pending.");
        }
        CourseMaintenanceTransferEntity transfer = new CourseMaintenanceTransferEntity();
        transfer.id = UUID.randomUUID();
        transfer.itemId = item.id;
        transfer.fromAccountId = actor.accountId();
        transfer.targetAccountId = targetAccountId;
        transfer.status = "PENDING";
        transfer.requestedAt = now;
        repo.persist(transfer);
        CourseMaintenanceEventEntity event = event(item, "TRANSFER_REQUESTED", actor, actor.accountId(),
                actor.accountId(), transfer.id, targetAccountId, null, null, null, now);
        workflow.notifyTransferRequested(item, event, transfer.id, targetAccountId);
    }

    private void resolveTransfer(Actor actor, CourseMaintenanceItemEntity item, UUID transferId, String status,
            Instant now) {
        if (transferId == null) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A transfer id is required.");
        }
        CourseMaintenanceTransferEntity transfer = repo.transfer(transferId)
                .filter(value -> value.itemId.equals(item.id) && "PENDING".equals(value.status))
                .orElseThrow(() -> CourseFailure.conflict("TRANSFER_NOT_PENDING", "The transfer is not pending."));
        if (item.assigneeId == null || !item.assigneeId.equals(transfer.fromAccountId)) {
            throw CourseFailure.conflict("TRANSFER_NOT_PENDING", "The transfer is not pending.");
        }
        if ("ACCEPTED".equals(status) || "REJECTED".equals(status)) {
            if (!canResolveTransfer(actor, item, transfer)) {
                throw CourseFailure.forbidden();
            }
        }
        if ("WITHDRAWN".equals(status) && !canWithdrawTransfer(actor, item, transfer)) {
            throw CourseFailure.forbidden();
        }
        transfer.status = status;
        transfer.resolvedAt = now;
        CourseMaintenanceEventEntity event;
        if ("ACCEPTED".equals(status)) {
            item.assigneeId = transfer.targetAccountId;
            item.disposition = "ASSIGNED";
            event = event(item, "TRANSFER_ACCEPTED", actor, transfer.fromAccountId, transfer.targetAccountId,
                    transfer.id, transfer.targetAccountId, null, null, null, now);
        } else if ("REJECTED".equals(status)) {
            event = event(item, "TRANSFER_REJECTED", actor, transfer.fromAccountId, transfer.fromAccountId,
                    transfer.id, transfer.targetAccountId, null, null, null, now);
        } else {
            event = event(item, "TRANSFER_WITHDRAWN", actor, transfer.fromAccountId, transfer.fromAccountId,
                    transfer.id, transfer.targetAccountId, null, null, null, now);
        }
        workflow.notifyItemEvent(item, event, NotificationEvents.COURSE_TRANSFER_RESOLVED, actor.accountId(),
                actor.admin(), transfer.fromAccountId, transfer.targetAccountId, actor.accountId());
    }

    private void returnToPool(Actor actor, CourseMaintenanceItemEntity item, Instant now) {
        if (!canActAsAssignee(actor, item)) {
            throw CourseFailure.forbidden();
        }
        closePendingTransfer(item, "ASSIGNEE_CHANGED", actor, now);
        UUID previous = item.assigneeId;
        item.assigneeId = null;
        item.disposition = workflow.qualifiedMaintainerIds(item.courseId).isEmpty()
                ? "ADMIN_PENDING" : "SHARED_POOL";
        CourseMaintenanceEventEntity event = event(item, "RETURNED_TO_POOL", actor, previous, null, null,
                null, null, null, null, now);
        workflow.notifyQueue(item, event, item.disposition);
    }

    private void updateProgress(Actor actor, CourseMaintenanceItemEntity item, String progress, Instant now) {
        if (!canActAsAssignee(actor, item)) {
            throw CourseFailure.forbidden();
        }
        if (progress == null || progress.isBlank()) {
            throw CourseFailure.badRequest("INVALID_ACTION", "Progress is required.");
        }
        String updatedProgress = progress.trim();
        boolean changed = !updatedProgress.equals(item.progress);
        item.progress = updatedProgress;
        CourseMaintenanceEventEntity event = event(item, "PROGRESS_UPDATED", actor, item.assigneeId, item.assigneeId,
                null, null, null, updatedProgress, null, now);
        if (changed) {
            workflow.notifyItemEvent(item, event, NotificationEvents.COURSE_PROGRESS_UPDATED, actor.accountId(),
                    actor.admin(), actor.accountId());
        }
    }

    private void complete(Actor actor, CourseMaintenanceItemEntity item, String conclusion, Instant now) {
        if (!canActAsAssignee(actor, item)) {
            throw CourseFailure.forbidden();
        }
        if (conclusion == null || conclusion.isBlank()) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A conclusion is required.");
        }
        closePendingTransfer(item, "ITEM_CLOSED", actor, now);
        UUID previous = item.assigneeId;
        item.status = "CLOSED";
        item.conclusion = conclusion.trim();
        item.closedAt = now;
        item.disposition = null;
        item.assigneeId = null;
        CourseMaintenanceEventEntity event = event(item, "COMPLETED", actor, previous, null, null, null, null, null,
                conclusion.trim(), now);
        workflow.notifyItemEvent(item, event, NotificationEvents.COURSE_COMPLETED, actor.accountId(), actor.admin(),
                previous, item.createdBy);
    }

    private void closePendingTransfer(CourseMaintenanceItemEntity item, String reason, Actor actor, Instant now) {
        repo.pendingTransfer(item.id).ifPresent(transfer -> {
            transfer.status = "AUTO_CLOSED";
            transfer.resolvedAt = now;
            transfer.closeReason = reason;
            CourseMaintenanceEventEntity event = event(item, "TRANSFER_AUTO_CLOSED", actor, transfer.fromAccountId,
                    transfer.fromAccountId,
                    transfer.id, transfer.targetAccountId, reason, null, null, now);
            workflow.notifyItemEvent(item, event, NotificationEvents.COURSE_TRANSFER_RESOLVED, actor.accountId(),
                    actor.admin(), transfer.fromAccountId, transfer.targetAccountId, actor.accountId());
        });
    }

    private CourseMaintenanceEventEntity event(CourseMaintenanceItemEntity item, String action, Actor actor,
            UUID from, UUID to, UUID transferId, UUID target, String reason, String progress, String conclusion,
            Instant occurredAt) {
        return workflow.appendEvent(item.id, repo.nextMaintenanceSeq(item.id), action, "ACCOUNT",
                actor.accountId(), from, to, transferId, target, reason, progress, conclusion, occurredAt);
    }

    private void authorize(CourseMaintenanceItemEntity item, Actor actor) {
        if (actor.admin()
                || actor.accountId().equals(item.assigneeId) && workflow.isEligibleAccount(actor.accountId())) {
            return;
        }
        if (workflow.isQualifiedMaintainer(item.courseId, actor.accountId())) {
            return;
        }
        throw CourseFailure.forbidden();
    }

    private CourseViews.MaintenanceItem view(CourseMaintenanceItemEntity item, Actor actor, boolean detail) {
        CourseEntity course = repo.course(item.courseId, false).orElse(null);
        CourseMaintenanceTransferEntity pending = repo.pendingTransfer(item.id).orElse(null);
        List<String> actions = allowedActions(item, actor, pending);
        List<CourseViews.MaintenanceCandidate> candidates = List.of();
        if (detail && actions.contains("REQUEST_TRANSFER")) {
            candidates = accountNames.transferCandidates(repo.maintainers(item.courseId).stream()
                    .map(row -> row.accountId)
                    .filter(id -> !id.equals(actor.accountId()))
                    .toList());
        }
        return new CourseViews.MaintenanceItem(item.id, item.courseId, course == null ? "" : course.name,
                item.sourceReviewRequestId, item.requirement, item.disposition, item.status,
                item.assigneeId == null ? null : account(item.assigneeId), item.revision, item.progress,
                item.conclusion, pending == null ? null : new CourseViews.MaintenanceTransfer(pending.id,
                        pending.targetAccountId, displayNames(List.of(pending.targetAccountId))
                                .getOrDefault(pending.targetAccountId, "目标维护人"), pending.requestedAt),
                candidates, actions, item.createdAt, item.updatedAt, item.closedAt);
    }

    private List<String> allowedActions(CourseMaintenanceItemEntity item, Actor actor,
            CourseMaintenanceTransferEntity pending) {
        if (!OPEN.equals(item.status)) {
            return List.of();
        }
        List<String> actions = new ArrayList<>();
        if (item.assigneeId == null) {
            if ("ADMIN_PENDING".equals(item.disposition) && actor.admin()) {
                actions.add("ASSIGN_FALLBACK");
                actions.add("CLAIM");
            } else if ("SHARED_POOL".equals(item.disposition) && (actor.admin()
                    || (repo.isMaintainer(item.courseId, actor.accountId())
                        && workflow.isEligibleAccount(actor.accountId())))) {
                actions.add("CLAIM");
            }
            return actions;
        }
        if (pending != null) {
            if (canResolveTransfer(actor, item, pending)) {
                actions.add("ACCEPT_TRANSFER");
                actions.add("REJECT_TRANSFER");
            }
            if (canWithdrawTransfer(actor, item, pending)) {
                actions.add("WITHDRAW_TRANSFER");
            }
        }
        if (canActAsAssignee(actor, item)) {
            if (pending == null) {
                actions.add("REQUEST_TRANSFER");
            }
            actions.add("RETURN_TO_POOL");
            actions.add("UPDATE_PROGRESS");
            actions.add("COMPLETE");
        }
        return actions;
    }

    private boolean canActAsAssignee(Actor actor, CourseMaintenanceItemEntity item) {
        return item.assigneeId != null && item.assigneeId.equals(actor.accountId())
                && (actor.admin() || workflow.isEligibleAccount(actor.accountId()));
    }

    private boolean canResolveTransfer(Actor actor, CourseMaintenanceItemEntity item,
            CourseMaintenanceTransferEntity transfer) {
        return actor.accountId().equals(transfer.targetAccountId)
                && workflow.isQualifiedMaintainer(item.courseId, actor.accountId());
    }

    private boolean canWithdrawTransfer(Actor actor, CourseMaintenanceItemEntity item,
            CourseMaintenanceTransferEntity transfer) {
        return canActAsAssignee(actor, item) && actor.accountId().equals(transfer.fromAccountId);
    }

    private CourseViews.MaintenanceEvent eventView(CourseMaintenanceEventEntity event) {
        String actorType = "SYSTEM".equals(event.actorType) ? "SYSTEM" : "USER";
        return new CourseViews.MaintenanceEvent(event.seq, event.occurredAt, actorType,
                event.actorId == null ? null : account(event.actorId), event.action,
                event.fromAssigneeId == null ? null : account(event.fromAssigneeId),
                event.toAssigneeId == null ? null : account(event.toAssigneeId), event.transferId,
                event.targetAccountId == null ? null : account(event.targetAccountId), event.reason,
                event.progress, event.conclusion);
    }
}
