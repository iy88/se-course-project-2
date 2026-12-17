package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.kernel.AccountEligibilityChanged;
import io.github.iy88.project2.course.CourseMaintainersChanged;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackHandling;

import java.time.Instant;
import java.util.TreeSet;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Connects account and course eligibility facts to the owning course and feedback services inside
 * the publishing transaction. No module reads another module's private tables.
 */
@Component
public class AccountEligibilityBridge {
    private final ObjectProvider<CourseMaintenanceService> courseMaintenance;
    private final ObjectProvider<FeedbackHandling> feedbackHandling;

    public AccountEligibilityBridge(ObjectProvider<CourseMaintenanceService> courseMaintenance,
            ObjectProvider<FeedbackHandling> feedbackHandling) {
        this.courseMaintenance = courseMaintenance;
        this.feedbackHandling = feedbackHandling;
    }

    @EventListener
    public void accountEligibilityChanged(AccountEligibilityChanged event) {
        Instant occurredAt = event.occurredAt() == null ? Instant.now() : event.occurredAt();
        CourseMaintenanceService courses = courseMaintenance.getIfAvailable();
        if (courses != null) {
            courses.reevaluateAccountEligibility(event.accountId(), occurredAt);
        }
        FeedbackHandling feedback = feedbackHandling.getIfAvailable();
        if (feedback != null) {
            feedback.reevaluateAssigneeEligibility(event.accountId(), occurredAt);
        }
    }

    @EventListener
    public void courseMaintainersChanged(CourseMaintainersChanged event) {
        FeedbackHandling feedback = feedbackHandling.getIfAvailable();
        if (feedback == null) {
            return;
        }
        Instant occurredAt = event.occurredAt() == null ? Instant.now() : event.occurredAt();
        for (java.util.UUID accountId : new TreeSet<>(event.removed())) {
            feedback.reevaluateAssigneeEligibility(accountId, occurredAt);
        }
    }
}
