package io.github.iy88.project2.account.maintenance;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.course.CourseMaintainersChanged;
import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.feedback.FeedbackHandling;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class AccountEligibilityBridgeTest {
    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

    private final FeedbackHandling feedback = mock(FeedbackHandling.class);
    private final AccountEligibilityBridge bridge = new AccountEligibilityBridge(feedback);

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

}
