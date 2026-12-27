package io.github.iy88.project2.search;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class EmbeddingReservationRecoveryTest {
    @Test
    void recoveryRequestedEventReleasesExpiredReservationsThroughTheConfiguredBudget() {
        var calls = mock(ModelCallRepository.class);
        var budget = mock(ModelBudgetPort.class);
        var recovery = new EmbeddingReservationRecovery(calls, budget);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(EmbeddingReservationRecovery.class, () -> recovery);
            context.refresh();
            context.publishEvent(new RecoveryRequested(UUID.randomUUID()));
        }
        verify(calls).recoverExpiredReservations(budget);
    }

    @Test
    void missingBudgetCannotDisableReservationRecovery() {
        var calls = mock(ModelCallRepository.class);
        assertThatThrownBy(() -> new EmbeddingReservationRecovery(calls, null))
                .isInstanceOf(NullPointerException.class);
        verifyNoInteractions(calls);
    }

    @Test
    void reservationFailureDoesNotEscapeTheRecoveryEvent() {
        var calls = mock(ModelCallRepository.class);
        var budget = mock(ModelBudgetPort.class);
        doThrow(new IllegalStateException("database unavailable"))
                .when(calls).recoverExpiredReservations(budget);
        var recovery = new EmbeddingReservationRecovery(calls, budget);
        assertThatCode(() -> recovery.recoveryRequested(new RecoveryRequested(UUID.randomUUID())))
                .doesNotThrowAnyException();
    }
}
