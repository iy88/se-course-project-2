package io.github.iy88.project2.course;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C-16 to C-18 maintenance items with the V8 transfer and history tables. */
@Service
public class CourseMaintenanceService extends CourseSupport {

    public CourseMaintenanceService(CourseRepository repo,
            org.springframework.beans.factory.ObjectProvider<CourseAccountNames> accountNames,
            org.springframework.beans.factory.ObjectProvider<io.github.iy88.project2.contracts.course.MaterialPorts>
                    materials) {
        super(repo, accountNames, materials);
    }

    public record ActionInput(String action, long expectedRevision, UUID targetAccountId, UUID transferId,
            String progress, String conclusion) { }

    @Transactional(readOnly = true)
    public CourseViews.MaintenancePage list(Actor actor, String status, String disposition, int page, int size) {
        String effectiveStatus = status == null ? OPEN : status;
        List<CourseMaintenanceItemEntity> rows = repo.maintenanceItems(effectiveStatus, disposition,
                actor.accountId(), actor.admin(), Math.toIntExact(pageOffset(page, size)), size);
        long total = repo.maintenanceCount(effectiveStatus, disposition, actor.accountId(), actor.admin());
        List<CourseViews.MaintenanceItem> items = new ArrayList<>();
        for (CourseMaintenanceItemEntity row : rows) {
            items.add(view(row, actor));
        }
        return new CourseViews.MaintenancePage(items, page, size, total);
    }

    @Transactional(readOnly = true)
    public CourseViews.MaintenanceItem get(Actor actor, UUID itemId) {
        CourseMaintenanceItemEntity item = repo.maintenanceItem(itemId, false).orElseThrow(() ->
                CourseFailure.notFound("MAINTENANCE_ITEM_NOT_FOUND", "Maintenance item not found."));
        authorize(item, actor);
        return view(item, actor);
    }

    @Transactional
    public CourseViews.MaintenanceItem act(Actor actor, UUID itemId, ActionInput input) {
        CourseMaintenanceItemEntity item = repo.maintenanceItem(itemId, true).orElseThrow(() ->
                CourseFailure.notFound("MAINTENANCE_ITEM_NOT_FOUND", "Maintenance item not found."));
        authorize(item, actor);
        if (!OPEN.equals(item.status)) {
            throw CourseFailure.conflict("ITEM_CLOSED", "The maintenance item is closed.");
        }
        if (input.expectedRevision() != item.revision) {
            throw CourseFailure.conflict("REVISION_CONFLICT", "The maintenance item changed; reload.",
                    java.util.Map.of("revision", item.revision));
        }
        String action = input.action() == null ? "" : input.action();
        switch (action) {
            case "CLAIM" -> claim(actor, item);
            case "ASSIGN_FALLBACK" -> assign(actor, item, input.targetAccountId());
            case "REQUEST_TRANSFER" -> requestTransfer(actor, item, input.targetAccountId());
            case "ACCEPT_TRANSFER" -> resolveTransfer(actor, item, input.transferId(), "ACCEPTED");
            case "REJECT_TRANSFER" -> resolveTransfer(actor, item, input.transferId(), "REJECTED");
            case "WITHDRAW_TRANSFER" -> resolveTransfer(actor, item, input.transferId(), "WITHDRAWN");
            case "RETURN_TO_POOL" -> returnToPool(actor, item);
            case "UPDATE_PROGRESS" -> updateProgress(actor, item, input.progress());
            case "COMPLETE" -> complete(actor, item, input.conclusion());
            default -> throw CourseFailure.badRequest("INVALID_ACTION", "Unsupported maintenance action.");
        }
        item.updatedAt = Instant.now();
        item.revision++;
        repo.flush();
        return view(item, actor);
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

    private void claim(Actor actor, CourseMaintenanceItemEntity item) {
        if (item.assigneeId != null) {
            throw CourseFailure.conflict("ITEM_ASSIGNED", "The item already has an assignee.");
        }
        if (!actor.admin() && !repo.isMaintainer(item.courseId, actor.accountId())) {
            throw CourseFailure.forbidden();
        }
        item.disposition = "ASSIGNED";
        item.assigneeId = actor.accountId();
        event(item, "CLAIMED", actor, null, actor.accountId(), null, null, null);
    }

    private void assign(Actor actor, CourseMaintenanceItemEntity item, UUID targetAccountId) {
        if (!actor.admin()) {
            throw CourseFailure.forbidden();
        }
        if (item.assigneeId != null) {
            throw CourseFailure.conflict("ITEM_ASSIGNED", "The item already has an assignee.");
        }
        if (targetAccountId == null) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A target account is required.");
        }
        if (!eligibleMaintainer(targetAccountId)) {
            if (!accountNamesAvailable()) {
                throw CourseFailure.unavailable();
            }
            throw CourseFailure.badRequest("ASSIGNEE_NOT_ELIGIBLE", "The target account cannot maintain courses.");
        }
        item.disposition = "ASSIGNED";
        item.assigneeId = targetAccountId;
        event(item, "ADMIN_ASSIGNED", actor, null, targetAccountId, null, targetAccountId, null);
    }

    private void requestTransfer(Actor actor, CourseMaintenanceItemEntity item, UUID targetAccountId) {
        if (!actor.accountId().equals(item.assigneeId)) {
            throw CourseFailure.forbidden();
        }
        if (targetAccountId == null || targetAccountId.equals(actor.accountId())) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A different target account is required.");
        }
        if (!repo.isMaintainer(item.courseId, targetAccountId)) {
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
        transfer.requestedAt = Instant.now();
        repo.persist(transfer);
        event(item, "TRANSFER_REQUESTED", actor, actor.accountId(), actor.accountId(), transfer.id,
                targetAccountId, null);
    }

    private void resolveTransfer(Actor actor, CourseMaintenanceItemEntity item, UUID transferId, String status) {
        if (transferId == null) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A transfer id is required.");
        }
        CourseMaintenanceTransferEntity transfer = repo.transfer(transferId)
                .filter(value -> value.itemId.equals(item.id) && "PENDING".equals(value.status))
                .orElseThrow(() -> CourseFailure.conflict("TRANSFER_NOT_PENDING", "The transfer is not pending."));
        if ("ACCEPTED".equals(status) && !actor.accountId().equals(transfer.targetAccountId)) {
            throw CourseFailure.forbidden();
        }
        if (("REJECTED".equals(status) || "WITHDRAWN".equals(status))
                && !actor.accountId().equals(transfer.targetAccountId)
                && !actor.accountId().equals(transfer.fromAccountId) && !actor.admin()) {
            throw CourseFailure.forbidden();
        }
        transfer.status = status;
        transfer.resolvedAt = Instant.now();
        if ("ACCEPTED".equals(status)) {
            item.assigneeId = transfer.targetAccountId;
            item.disposition = "ASSIGNED";
            event(item, "TRANSFER_ACCEPTED", actor, transfer.fromAccountId, transfer.targetAccountId, transfer.id,
                    transfer.targetAccountId, null);
        } else if ("REJECTED".equals(status)) {
            event(item, "TRANSFER_REJECTED", actor, transfer.fromAccountId, transfer.fromAccountId, transfer.id,
                    transfer.targetAccountId, null);
        } else {
            event(item, "TRANSFER_WITHDRAWN", actor, transfer.fromAccountId, transfer.fromAccountId, transfer.id,
                    transfer.targetAccountId, null);
        }
    }

    private void returnToPool(Actor actor, CourseMaintenanceItemEntity item) {
        if (item.assigneeId == null || !item.assigneeId.equals(actor.accountId()) && !actor.admin()) {
            throw CourseFailure.forbidden();
        }
        closePendingTransfer(item, "ASSIGNEE_CHANGED", actor);
        UUID previous = item.assigneeId;
        item.assigneeId = null;
        item.disposition = repo.maintainers(item.courseId).isEmpty() ? "ADMIN_PENDING" : "SHARED_POOL";
        event(item, "RETURNED_TO_POOL", actor, previous, null, null, null, null);
    }

    private void updateProgress(Actor actor, CourseMaintenanceItemEntity item, String progress) {
        if (item.assigneeId == null || !item.assigneeId.equals(actor.accountId()) && !actor.admin()) {
            throw CourseFailure.forbidden();
        }
        if (progress == null || progress.isBlank()) {
            throw CourseFailure.badRequest("INVALID_ACTION", "Progress is required.");
        }
        item.progress = progress.trim();
        event(item, "PROGRESS_UPDATED", actor, item.assigneeId, item.assigneeId, null, null, progress.trim());
    }

    private void complete(Actor actor, CourseMaintenanceItemEntity item, String conclusion) {
        if (item.assigneeId == null || !item.assigneeId.equals(actor.accountId()) && !actor.admin()) {
            throw CourseFailure.forbidden();
        }
        if (conclusion == null || conclusion.isBlank()) {
            throw CourseFailure.badRequest("INVALID_ACTION", "A conclusion is required.");
        }
        closePendingTransfer(item, "ITEM_CLOSED", actor);
        UUID previous = item.assigneeId;
        item.status = "CLOSED";
        item.conclusion = conclusion.trim();
        item.closedAt = Instant.now();
        item.disposition = null;
        item.assigneeId = null;
        event(item, "COMPLETED", actor, previous, null, null, null, conclusion.trim());
    }

    private void closePendingTransfer(CourseMaintenanceItemEntity item, String reason, Actor actor) {
        repo.pendingTransfer(item.id).ifPresent(transfer -> {
            transfer.status = "AUTO_CLOSED";
            transfer.resolvedAt = Instant.now();
            transfer.closeReason = reason;
            event(item, "TRANSFER_AUTO_CLOSED", actor, transfer.fromAccountId, transfer.fromAccountId, transfer.id,
                    transfer.targetAccountId, reason);
        });
    }

    private void event(CourseMaintenanceItemEntity item, String action, Actor actor, UUID from, UUID to,
            UUID transferId, UUID target, String reason) {
        CourseMaintenanceEventEntity event = new CourseMaintenanceEventEntity();
        event.id = UUID.randomUUID();
        event.itemId = item.id;
        event.seq = repo.nextMaintenanceSeq(item.id);
        event.occurredAt = Instant.now();
        event.actorType = "ACCOUNT";
        event.actorId = actor.accountId();
        event.action = action;
        event.fromAssigneeId = from;
        event.toAssigneeId = to;
        event.transferId = transferId;
        event.targetAccountId = target;
        event.reason = reason;
        repo.persist(event);
    }

    private void authorize(CourseMaintenanceItemEntity item, Actor actor) {
        if (actor.admin() || actor.accountId().equals(item.assigneeId)) {
            return;
        }
        if (repo.isMaintainer(item.courseId, actor.accountId())) {
            return;
        }
        throw CourseFailure.forbidden();
    }

    private CourseViews.MaintenanceItem view(CourseMaintenanceItemEntity item, Actor actor) {
        CourseEntity course = repo.course(item.courseId, false).orElse(null);
        CourseMaintenanceTransferEntity pending = repo.pendingTransfer(item.id).orElse(null);
        return new CourseViews.MaintenanceItem(item.id, item.courseId, course == null ? "" : course.name,
                item.sourceReviewRequestId, item.requirement, item.disposition, item.status,
                item.assigneeId == null ? null : account(item.assigneeId), null, item.revision, item.progress,
                item.conclusion, pending == null ? null : new CourseViews.MaintenanceTransfer(pending.id,
                        pending.targetAccountId, pending.requestedAt),
                allowedActions(item, actor), item.createdAt, item.updatedAt, item.closedAt);
    }

    private List<String> allowedActions(CourseMaintenanceItemEntity item, Actor actor) {
        if (!OPEN.equals(item.status)) {
            return List.of();
        }
        List<String> actions = new ArrayList<>();
        if (item.assigneeId == null) {
            if (actor.admin()) {
                actions.add("ASSIGN_FALLBACK");
            }
            if (repo.isMaintainer(item.courseId, actor.accountId())) {
                actions.add("CLAIM");
            }
            return actions;
        }
        CourseMaintenanceTransferEntity pending = repo.pendingTransfer(item.id).orElse(null);
        if (pending != null) {
            if (pending.targetAccountId.equals(actor.accountId())) {
                actions.add("ACCEPT_TRANSFER");
                actions.add("REJECT_TRANSFER");
            }
            if (pending.fromAccountId.equals(actor.accountId())) {
                actions.add("WITHDRAW_TRANSFER");
            }
        }
        if (item.assigneeId.equals(actor.accountId()) || actor.admin()) {
            if (pending == null) {
                actions.add("REQUEST_TRANSFER");
            }
            actions.add("RETURN_TO_POOL");
            actions.add("UPDATE_PROGRESS");
            actions.add("COMPLETE");
        }
        return actions;
    }

    private CourseViews.MaintenanceEvent eventView(CourseMaintenanceEventEntity event) {
        return new CourseViews.MaintenanceEvent(event.seq, event.occurredAt, event.actorType,
                event.actorId == null ? null : account(event.actorId), event.action,
                event.fromAssigneeId == null ? null : account(event.fromAssigneeId),
                event.toAssigneeId == null ? null : account(event.toAssigneeId), event.transferId,
                event.targetAccountId == null ? null : account(event.targetAccountId), event.reason,
                event.progress, event.conclusion);
    }
}
