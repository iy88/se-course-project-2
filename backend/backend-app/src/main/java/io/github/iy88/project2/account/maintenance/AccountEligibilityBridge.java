package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.course.CourseMaintainersChanged;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackHandling;

import java.time.Instant;
import java.util.UUID;
import java.util.TreeSet;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Keeps the C-15 course maintainer change synchronous with the owning feedback transaction.
 * Identity changes use the durable identity.changed.course/feedback routes instead.
 */
@Component
public class AccountEligibilityBridge {
    private final ObjectProvider<FeedbackHandling> feedbackHandling;

    public AccountEligibilityBridge(ObjectProvider<CourseMaintenanceService> courseMaintenance,
            ObjectProvider<FeedbackHandling> feedbackHandling) {
        this.feedbackHandling = feedbackHandling;
    }

    @EventListener
    public void courseMaintainersChanged(CourseMaintainersChanged event) {
        FeedbackHandling feedback = feedbackHandling.getIfAvailable();
        if (feedback == null) {
            return;
        }
        Instant occurredAt = event.occurredAt() == null ? Instant.now() : event.occurredAt();
        for (UUID accountId : new TreeSet<>(event.removed())) {
            feedback.reevaluateAssigneeEligibility(accountId, occurredAt);
        }
    }
}
