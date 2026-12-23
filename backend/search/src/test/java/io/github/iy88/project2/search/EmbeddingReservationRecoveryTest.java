package io.github.iy88.project2.search;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class EmbeddingReservationRecoveryTest {
    @Test
    void recoveryRequestedEventReleasesExpiredReservationsThroughTheConfiguredBudget() {
        var calls = mock(ModelCallRepository.class);
        var budget = mock(ModelBudgetPort.class);
        ObjectProvider<ModelBudgetPort> budgets = providerAccepting(budget);
        var recovery = new EmbeddingReservationRecovery(calls, budgets);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(EmbeddingReservationRecovery.class, () -> recovery);
            context.refresh();
            context.publishEvent(new RecoveryRequested(UUID.randomUUID()));
        }
        verify(calls).recoverExpiredReservations(budget);
    }

    @Test
    void missingBudgetLeavesReservationsUntouched() {
        var calls = mock(ModelCallRepository.class);
        ObjectProvider<ModelBudgetPort> budgets = providerAccepting(null);
        var recovery = new EmbeddingReservationRecovery(calls, budgets);
        recovery.recoveryRequested(new RecoveryRequested(UUID.randomUUID()));
        verifyNoInteractions(calls);
    }

    @Test
    void reservationFailureDoesNotEscapeTheRecoveryEvent() {
        var calls = mock(ModelCallRepository.class);
        var budget = mock(ModelBudgetPort.class);
        doThrow(new IllegalStateException("database unavailable"))
                .when(calls).recoverExpiredReservations(budget);
        var recovery = new EmbeddingReservationRecovery(calls, providerAccepting(budget));
        assertThatCode(() -> recovery.recoveryRequested(new RecoveryRequested(UUID.randomUUID())))
                .doesNotThrowAnyException();
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ModelBudgetPort> providerAccepting(ModelBudgetPort budget) {
        ObjectProvider<ModelBudgetPort> budgets = mock(ObjectProvider.class);
        doAnswer(invocation -> {
            Consumer<ModelBudgetPort> consumer = invocation.getArgument(0);
            if (budget != null) {
                consumer.accept(budget);
            }
            return null;
        }).when(budgets).ifAvailable(any());
        return budgets;
    }
}
