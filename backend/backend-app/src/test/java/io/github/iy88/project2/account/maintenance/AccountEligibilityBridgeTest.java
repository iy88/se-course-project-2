package io.github.iy88.project2.account.maintenance;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.course.CourseMaintainersChanged;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.feedback.FeedbackHandling;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

class AccountEligibilityBridgeTest {
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    private final CourseMaintenanceService courses = mock(CourseMaintenanceService.class);
    private final FeedbackHandling feedback = mock(FeedbackHandling.class);
    private final AccountEligibilityBridge bridge = new AccountEligibilityBridge(provider(courses), provider(feedback));

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void courseMaintainerChangeReevaluatesFeedbackForRemovedAccountsInSortedOrder() {
        UUID first = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID second = UUID.fromString("00000000-0000-4000-8000-000000000002");
        UUID courseId = UUID.randomUUID();

        bridge.courseMaintainersChanged(new CourseMaintainersChanged(courseId, UUID.randomUUID(), Set.of(),
                Set.of(second, first), NOW));

        InOrder order = inOrder(feedback);
        order.verify(feedback).reevaluateAssigneeEligibility(first, NOW);
        order.verify(feedback).reevaluateAssigneeEligibility(second, NOW);
    }

    @Test
    void c15ListenerFailureStillPropagatesSoTheSourceTransactionRollsBack() {
        UUID accountId = UUID.randomUUID();
        org.mockito.Mockito.doThrow(new FeedbackFailure(503, "FEEDBACK_UNAVAILABLE", "unavailable"))
                .when(feedback).reevaluateAssigneeEligibility(accountId, NOW);

        assertThatThrownBy(() -> bridge.courseMaintainersChanged(new CourseMaintainersChanged(UUID.randomUUID(),
                UUID.randomUUID(), Set.of(), Set.of(accountId), NOW)))
                .isInstanceOf(FeedbackFailure.class);
        verify(feedback).reevaluateAssigneeEligibility(accountId, NOW);
    }

    @Test
    void excludedConsumerIsSkippedForC15() {
        AccountEligibilityBridge isolated = new AccountEligibilityBridge(provider(courses), provider(null));
        isolated.courseMaintainersChanged(new CourseMaintainersChanged(UUID.randomUUID(), UUID.randomUUID(),
                Set.of(), Set.of(UUID.randomUUID()), NOW));

        verify(courses, never()).reevaluateAccountEligibility(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }
}
