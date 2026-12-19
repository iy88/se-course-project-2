package io.github.iy88.project2.course;

import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.stereotype.Component;

/** Shared maintenance history, queue notification, and C-15 convergence rules. */
@Component
final class CourseMaintenanceWorkflow {
    private final CourseRepository repo;
    private final CourseAccountNames accountNames;
    private final NotificationRegistration notifications;
    private final ActiveAdministratorReader administrators;

    CourseMaintenanceWorkflow(CourseRepository repo, CourseAccountNames accountNames,
            NotificationRegistration notifications, ActiveAdministratorReader administrators) {
        this.repo = repo;
        this.accountNames = accountNames;
        this.notifications = notifications;
        this.administrators = administrators;
    }

    CourseMaintenanceEventEntity appendEvent(UUID itemId, int seq, String action, String actorType,
            UUID actorId, UUID fromAssigneeId, UUID toAssigneeId, UUID transferId, UUID targetAccountId,
            String reason, String progress, String conclusion, Instant occurredAt) {
        CourseMaintenanceEventEntity event = new CourseMaintenanceEventEntity();
        event.id = UUID.randomUUID();
        event.itemId = itemId;
        event.seq = seq;
        event.occurredAt = occurredAt;
        event.actorType = actorType;
        event.actorId = actorId;
        event.action = action;
        event.fromAssigneeId = fromAssigneeId;
        event.toAssigneeId = toAssigneeId;
        event.transferId = transferId;
        event.targetAccountId = targetAccountId;
        event.reason = reason;
        event.progress = progress;
        event.conclusion = conclusion;
        repo.persist(event);
        return event;
    }

    Set<UUID> qualifiedMaintainerIds(UUID courseId) {
        return qualifiedMaintainerIds(courseId, false);
    }

    private Set<UUID> qualifiedMaintainerIds(UUID courseId, boolean strict) {
        TreeSet<UUID> qualified = new TreeSet<>();
        for (CourseMaintainerEntity maintainer : repo.maintainers(courseId)) {
            boolean eligible = strict && accountNames instanceof CourseAccountEligibility accounts
                    ? accounts.eligibleMaintainerOrUnavailable(maintainer.accountId)
                    : accountNames.eligibleMaintainer(maintainer.accountId);
            if (eligible) {
                qualified.add(maintainer.accountId);
            }
        }
        return qualified;
    }

    boolean isQualifiedMaintainer(UUID courseId, UUID accountId) {
        return repo.isMaintainer(courseId, accountId) && accountNames.eligibleMaintainer(accountId);
    }

    boolean isEligibleAccount(UUID accountId) {
        return accountNames.eligibleMaintainer(accountId);
    }

    boolean requireEligibleAccount(UUID accountId) {
        return eligibleMaintainer(accountNames, accountId, true);
    }

    /** Adds the maintainer relation only when it is missing and records the C-15 event. */
    boolean ensureMaintainer(UUID courseId, UUID targetAccountId, CourseSupport.Actor actor, Instant now) {
        if (repo.isMaintainer(courseId, targetAccountId)) {
            return false;
        }
        CourseMaintainerEntity maintainer = new CourseMaintainerEntity();
        maintainer.id = UUID.randomUUID();
        maintainer.courseId = courseId;
        maintainer.accountId = targetAccountId;
        maintainer.grantedBy = actor.accountId();
        maintainer.grantedAt = now;
        repo.persist(maintainer);
        CourseMaintainerEventEntity event = new CourseMaintainerEventEntity();
        event.id = UUID.randomUUID();
        event.courseId = courseId;
        event.accountId = targetAccountId;
        event.changeType = actor.admin() ? "ADMIN_ASSIGNED" : "ADDED";
        event.actorId = actor.accountId();
        event.actorRole = actor.role();
        event.occurredAt = now;
        repo.persist(event);
        return true;
    }

    void notifyQueue(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event,
            String disposition) {
        notifyQueue(item, event, disposition, null);
    }

    void notifyQueue(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event,
            String disposition, Set<UUID> recipientOverride) {
        String eventType;
        Set<UUID> recipients;
        if ("SHARED_POOL".equals(disposition)) {
            eventType = NotificationEvents.COURSE_POOL_AVAILABLE;
            recipients = recipientOverride == null ? qualifiedMaintainerIds(item.courseId)
                    : recipientOverride;
        } else if ("ADMIN_PENDING".equals(disposition)) {
            eventType = NotificationEvents.COURSE_ADMIN_FALLBACK;
            recipients = recipientOverride == null ? activeAdministrators() : recipientOverride;
        } else {
            return;
        }
        registerHistory(item, event, eventType, recipients, null);
    }

    /** New open items notify active administrators and qualified maintainers as one audience. */
    void notifyCreated(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event,
            String disposition) {
        if ("SHARED_POOL".equals(disposition)) {
            Set<UUID> recipients = new TreeSet<>(activeAdministrators());
            recipients.addAll(qualifiedMaintainerIds(item.courseId));
            registerHistory(item, event, NotificationEvents.COURSE_POOL_AVAILABLE, recipients, null);
        } else if ("ADMIN_PENDING".equals(disposition)) {
            registerHistory(item, event, NotificationEvents.COURSE_ADMIN_FALLBACK, activeAdministrators(), null);
        }
    }

    void notifyReviewSubmitted(UUID requestId, Instant occurredAt) {
        Set<UUID> recipients = activeAdministrators();
        if (recipients.isEmpty()) {
            return;
        }
        notifications.register(new NotificationIntent(NotificationEvents.COURSE_REVIEW_REQUEST, requestId,
                "submitted", NotificationEvents.COURSE_REVIEW_SUBMITTED, occurredAt, recipients, null));
    }

    void notifyAssigned(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event, UUID targetId) {
        if (targetId == null) {
            return;
        }
        registerHistory(item, event, NotificationEvents.COURSE_ASSIGNED, Set.of(targetId), null);
    }

    void notifyTransferRequested(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event,
            UUID transferId, UUID targetId) {
        if (targetId == null) {
            return;
        }
        registerHistory(item, event, NotificationEvents.COURSE_TRANSFER_REQUESTED, Set.of(targetId), transferId);
    }

    void notifyPoolRecipientAdded(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event,
            Set<UUID> newRecipients) {
        if (newRecipients == null || newRecipients.isEmpty()) {
            return;
        }
        registerHistory(item, event, NotificationEvents.COURSE_POOL_AVAILABLE, newRecipients, null);
    }

    /** Registers one item change for active administrators and each visible authorized participant. */
    void notifyItemEvent(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event, String eventType,
            UUID actorId, boolean actorAdmin, UUID... candidates) {
        Set<UUID> administrative = new TreeSet<>(activeAdministrators());
        if (actorAdmin && actorId != null) {
            administrative.add(actorId);
        }
        Set<UUID> recipients = new TreeSet<>(administrative);
        Set<UUID> qualified = null;
        for (UUID candidate : candidates) {
            if (candidate == null || recipients.contains(candidate)) {
                continue;
            }
            if (candidate.equals(item.assigneeId) && isEligibleAccount(candidate)) {
                recipients.add(candidate);
                continue;
            }
            if (qualified == null) {
                qualified = qualifiedMaintainerIds(item.courseId);
            }
            if (qualified.contains(candidate)) {
                recipients.add(candidate);
            }
        }
        registerHistory(item, event, eventType, recipients, null);
    }

    private void registerHistory(CourseMaintenanceItemEntity item, CourseMaintenanceEventEntity event,
            String eventType, Set<UUID> recipients, UUID transferId) {
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        notifications.register(new NotificationIntent(NotificationEvents.COURSE_MAINTENANCE_ITEM, item.id,
                "history:" + event.seq, eventType, event.occurredAt, recipients, transferId));
    }

    private Set<UUID> activeAdministrators() {
        Set<UUID> ids;
        try {
            ids = administrators.listActiveAdministratorIds();
        } catch (RuntimeException failure) {
            throw CourseFailure.unavailable();
        }
        if (ids == null) {
            throw CourseFailure.unavailable();
        }
        return new TreeSet<>(ids);
    }

    void reevaluateAfterMaintainerChange(UUID courseId, CourseSupport.Actor actor, Set<UUID> added,
            Set<UUID> removed, Instant now) {
        reevaluate(courseId, added, now, null, false);
    }

    /** Re-checks open items for an account whose enabled or qualification state changed. */
    void reevaluateAfterEligibilityChange(UUID courseId, UUID accountId, boolean eligible, Instant now) {
        Set<UUID> added = eligible ? Set.of(accountId) : Set.of();
        reevaluate(courseId, added, now, accountId, false);
    }

    /** Durable identity consumer path: query live eligibility and only converge current issues. */
    void reevaluateAfterIdentityChange(UUID courseId, UUID accountId, String changeType, Instant now) {
        boolean eligible = requireEligibleAccount(accountId);
        boolean permitsGain = changeType == null || "ACCOUNT_ENABLED".equals(changeType)
                || "QUALIFICATION_APPROVED".equals(changeType);
        Set<UUID> added = eligible && permitsGain ? Set.of(accountId) : Set.of();
        reevaluate(courseId, added, now, accountId, true);
    }

    private void reevaluate(UUID courseId, Set<UUID> added, Instant now, UUID eligibilityAccountId,
            boolean strict) {
        Set<UUID> qualified = qualifiedMaintainerIds(courseId, strict);
        for (CourseMaintenanceItemEntity item : repo.openMaintenanceItemsForCourse(courseId)) {
            boolean changed = item.assigneeId == null
                    ? reevaluateQueue(item, qualified, added, now, eligibilityAccountId)
                    : reevaluateAssignment(item, qualified, now, strict);
            if (changed) {
                item.updatedAt = now;
                item.revision++;
            }
        }
    }

    private boolean reevaluateAssignment(CourseMaintenanceItemEntity item, Set<UUID> qualified, Instant now,
            boolean strict) {
        CourseMaintenanceTransferEntity pending = repo.pendingTransfer(item.id).orElse(null);
        if (assigneeStillQualified(item.assigneeId, qualified, strict)) {
            if (pending != null && !qualified.contains(pending.targetAccountId)) {
                closePendingTransfer(item, pending, "TARGET_INELIGIBLE", now);
                return true;
            }
            return false;
        }
        if (pending != null) {
            closePendingTransfer(item, pending, "ASSIGNEE_CHANGED", now);
        }
        UUID previous = item.assigneeId;
        item.assigneeId = null;
        item.disposition = queueFor(qualified);
        CourseMaintenanceEventEntity event = appendEvent(item.id, repo.nextMaintenanceSeq(item.id),
                "ASSIGNEE_INELIGIBLE", "SYSTEM", null, previous, null, null, null,
                "ASSIGNEE_INELIGIBLE", null, null, now);
        notifyQueue(item, event, item.disposition, "SHARED_POOL".equals(item.disposition) ? qualified : null);
        return true;
    }

    private boolean reevaluateQueue(CourseMaintenanceItemEntity item, Set<UUID> qualified, Set<UUID> added,
            Instant now, UUID eligibilityAccountId) {
        String disposition = queueFor(qualified);
        if (!disposition.equals(item.disposition)) {
            item.disposition = disposition;
            String action = "SHARED_POOL".equals(disposition) ? "RETURNED_TO_POOL" : "RETURNED_TO_ADMIN";
            CourseMaintenanceEventEntity event = appendEvent(item.id, repo.nextMaintenanceSeq(item.id),
                    action, "SYSTEM", null, null, null, null, eligibilityAccountId, action, null, null, now);
            notifyQueue(item, event, disposition, "SHARED_POOL".equals(disposition) ? qualified : null);
            return true;
        }
        if (!"SHARED_POOL".equals(disposition) || added.isEmpty()) {
            return false;
        }
        Set<UUID> recipients = new TreeSet<>(added);
        recipients.retainAll(qualified);
        if (recipients.isEmpty() || alreadyHandledEligibilityEvent(item.id, now, eligibilityAccountId)) {
            return false;
        }
        CourseMaintenanceEventEntity event = appendEvent(item.id, repo.nextMaintenanceSeq(item.id),
                "POOL_RECIPIENT_ADDED", "SYSTEM", null, null, null, null,
                eligibilityAccountId, "POOL_RECIPIENT_ADDED", null, null, now);
        notifyPoolRecipientAdded(item, event, recipients);
        return true;
    }

    private static String queueFor(Set<UUID> qualified) {
        return qualified.isEmpty() ? "ADMIN_PENDING" : "SHARED_POOL";
    }

    private boolean alreadyHandledEligibilityEvent(UUID itemId, Instant now, UUID eligibilityAccountId) {
        if (eligibilityAccountId == null) {
            return false;
        }
        Instant occurredAt = now.truncatedTo(ChronoUnit.MICROS);
        return repo.maintenanceEvents(itemId).stream()
                .filter(event -> eligibilityAccountId.equals(event.targetAccountId) && event.occurredAt != null
                        && event.occurredAt.truncatedTo(ChronoUnit.MICROS).equals(occurredAt))
                .anyMatch(event -> "RETURNED_TO_POOL".equals(event.action)
                        || "POOL_RECIPIENT_ADDED".equals(event.action));
    }

    private boolean assigneeStillQualified(UUID assigneeId, Set<UUID> qualified, boolean strict) {
        boolean administrator = strict
                ? administrator(accountNames, assigneeId, true) : accountNames.administrator(assigneeId);
        return administrator || qualified.contains(assigneeId);
    }

    private static boolean eligibleMaintainer(CourseAccountNames names, UUID accountId, boolean strict) {
        if (strict && names instanceof CourseAccountEligibility accounts) {
            return accounts.eligibleMaintainerOrUnavailable(accountId);
        }
        return names.eligibleMaintainer(accountId);
    }

    private static boolean administrator(CourseAccountNames names, UUID accountId, boolean strict) {
        if (strict && names instanceof CourseAccountEligibility accounts) {
            return accounts.administratorOrUnavailable(accountId);
        }
        return names.administrator(accountId);
    }

    private void closePendingTransfer(CourseMaintenanceItemEntity item, CourseMaintenanceTransferEntity pending,
            String reason, Instant now) {
        pending.status = "AUTO_CLOSED";
        pending.resolvedAt = now;
        pending.closeReason = reason;
        CourseMaintenanceEventEntity event = appendEvent(item.id, repo.nextMaintenanceSeq(item.id),
                "TRANSFER_AUTO_CLOSED", "SYSTEM", null,
                pending.fromAccountId, pending.fromAccountId, pending.id, pending.targetAccountId, reason,
                null, null, now);
        notifyItemEvent(item, event, NotificationEvents.COURSE_TRANSFER_RESOLVED, null, false,
                pending.fromAccountId, pending.targetAccountId);
    }
}
