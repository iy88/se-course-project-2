package io.github.iy88.project2.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class NotificationInboxServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");
    private static final UUID EPOCH = UUID.randomUUID();
    private static final UUID INTENT_ID = UUID.randomUUID();
    private static final UUID RECIPIENT_A = UUID.randomUUID();
    private static final UUID RECIPIENT_B = UUID.randomUUID();

    private final NotificationOutboxRepository repository = mock(NotificationOutboxRepository.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private NotificationInboxService service;

    @BeforeEach
    void setUp() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        service = new NotificationInboxService(repository, outbox, runtime, Clock.fixed(NOW, ZoneOffset.UTC));
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        currentIntent("PENDING", 0, 1);
        when(repository.recipientIds(INTENT_ID)).thenReturn(List.of(RECIPIENT_A, RECIPIENT_B));
    }

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void deliversAllRecipientsOnceAndMarksSent() {
        service.deliver(INTENT_ID, 1);

        verify(repository, times(2)).insertNotification(any(), eq(INTENT_ID), any(), eq("你的反馈已回复"), eq(NOW));
        verify(repository).markSent(INTENT_ID, 1, NOW);
    }

    @Test
    void redeliveryRepairsMissingRowsWithoutTouchingReadStateOrDeliveredAt() {
        currentIntent("SENT", 0, 1);

        service.deliver(INTENT_ID, 1);

        verify(repository, times(2)).insertNotification(any(), eq(INTENT_ID), any(), eq("你的反馈已回复"), eq(NOW));
        verify(repository, never()).markSent(any(), anyInt(), any());
    }

    @Test
    void missingIntentIsReportedAsNotFound() {
        when(repository.lock(INTENT_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deliver(INTENT_ID, 1))
                .isInstanceOf(NotificationInboxService.IntentNotFoundException.class);
    }

    @Test
    void failureSchedulesNextDurableRoundAtOneFiveAndFifteenMinutes() {
        service.recordFailure(INTENT_ID, 1, "NOTIFICATION_DB_UNAVAILABLE", UUID.randomUUID());

        verify(repository).markFailureScheduled(INTENT_ID, 1, 1, 2, "NOTIFICATION_DB_UNAVAILABLE");
        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outbox).persist(captor.capture());
        assertThat(captor.getValue().envelope().eventOrTaskId()).isEqualTo(INTENT_ID);
        assertThat(captor.getValue().envelope().sourceId()).isEqualTo(INTENT_ID);
        assertThat(captor.getValue().envelope().payloadRef()).isEqualTo(INTENT_ID.toString());
        assertThat(captor.getValue().envelope().dispatchNo()).isEqualTo(2);
        assertThat(captor.getValue().availableAt()).isEqualTo(NOW.plusSeconds(60));
        verify(repository, never()).markFailed(any(), anyInt(), anyInt(), any());
        verify(repository, never()).insertDeadLetter(any(), any(), any(), any(), any(), any());
    }

    @Test
    void laterFailuresUseFiveThenFifteenMinuteBackoffAndKeepIntentIdReference() {
        currentIntent("PENDING", 1, 2);
        service.recordFailure(INTENT_ID, 2, "E", UUID.randomUUID());
        currentIntent("PENDING", 2, 3);
        service.recordFailure(INTENT_ID, 3, "E", UUID.randomUUID());

        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outbox, times(2)).persist(captor.capture());
        assertThat(captor.getAllValues()).extracting(message -> message.envelope().dispatchNo())
                .containsExactly(3, 4);
        assertThat(captor.getAllValues()).extracting(MessageIntent::availableAt)
                .containsExactly(NOW.plusSeconds(300), NOW.plusSeconds(900));
        assertThat(captor.getAllValues()).extracting(message -> message.envelope().sourceId())
                .containsOnly(INTENT_ID);
        verify(repository).markFailureScheduled(INTENT_ID, 2, 2, 3, "E");
        verify(repository).markFailureScheduled(INTENT_ID, 3, 3, 4, "E");
    }

    @Test
    void exhaustedFailuresAreMarkedFailedWithSanitizedDeadLetterDiagnostic() {
        currentIntent("PENDING", 3, 4);

        service.recordFailure(INTENT_ID, 4, "NOTIFICATION_DATA_INTEGRITY", UUID.randomUUID());

        verify(repository).markFailed(INTENT_ID, 4, 4, "NOTIFICATION_DATA_INTEGRITY");
        verify(repository).insertDeadLetter(eq(EPOCH), any(), eq(INTENT_ID), eq("NOTIFICATION_DATA_INTEGRITY"),
                any(), eq(NOW));
        verify(outbox, never()).persist(any());
        verify(repository, never()).markFailureScheduled(any(), anyInt(), anyInt(), anyInt(), any());
    }

    @Test
    void earlierFailedDispatchReplayCannotDeliverAheadOfBackoffOrAdvanceRetry() {
        currentIntent("PENDING", 1, 2);
        UUID failedMessageId = UUID.randomUUID();

        assertThat(service.recordFailure(INTENT_ID, 1, "NOTIFICATION_DB_UNAVAILABLE", failedMessageId)).isFalse();

        verify(outbox, never()).persist(any());
        verify(repository, never()).markFailureScheduled(any(), anyInt(), anyInt(), anyInt(), any());
        verify(repository, never()).markFailed(any(), anyInt(), anyInt(), any());
        verify(repository, never()).insertDeadLetter(any(), any(), any(), any(), any(), any());
        assertThatThrownBy(() -> service.deliver(INTENT_ID, 1))
                .isInstanceOf(NotificationInboxService.StaleDispatchException.class)
                .hasMessageContaining("stale");
        verify(repository, never()).insertNotification(any(), any(), any(), any(), any());
        verify(repository, never()).markSent(any(), anyInt(), any());

        service.deliver(INTENT_ID, 2);
        verify(repository, times(2)).insertNotification(any(), eq(INTENT_ID), any(), eq("你的反馈已回复"), eq(NOW));
        verify(repository).markSent(INTENT_ID, 2, NOW);
    }

    @Test
    void failedIntentReplayIsTerminalAndDoesNotClearDiagnostic() {
        currentIntent("FAILED", 4, 4);

        assertThatThrownBy(() -> service.deliver(INTENT_ID, 4))
                .isInstanceOf(NotificationInboxService.FailedIntentException.class);
        assertThat(service.recordFailure(INTENT_ID, 4, "X", UUID.randomUUID())).isFalse();

        verify(repository, never()).insertNotification(any(), any(), any(), any(), any());
        verify(repository, never()).markSent(any(), anyInt(), any());
        verify(repository, never()).markFailed(any(), anyInt(), anyInt(), any());
        verify(repository, never()).markFailureScheduled(any(), anyInt(), anyInt(), anyInt(), any());
        verify(repository, never()).insertDeadLetter(any(), any(), any(), any(), any(), any());
        verify(outbox, never()).persist(any());
    }

    @Test
    void sentOrAlreadyFailedIntentIsNotCountedAgain() {
        currentIntent("SENT", 0, 1);
        assertThat(service.recordFailure(INTENT_ID, 1, "X", UUID.randomUUID())).isFalse();
        currentIntent("FAILED", 4, 4);
        assertThat(service.recordFailure(INTENT_ID, 4, "X", UUID.randomUUID())).isFalse();
        verify(repository, never()).markFailed(any(), anyInt(), anyInt(), any());
        verify(repository, never()).markFailureScheduled(any(), anyInt(), anyInt(), anyInt(), any());
        assertThat(NotificationInboxService.sanitizeErrorCode(null)).isEqualTo("NOTIFICATION_DELIVERY_FAILED");
        assertThat(NotificationInboxService.sanitizeErrorCode("  X  ")).isEqualTo("X");
    }

    private void currentIntent(String state, int attemptCount, int dispatchNo) {
        NotificationOutboxEntity current = intent(state, attemptCount, dispatchNo);
        when(repository.lock(INTENT_ID)).thenReturn(Optional.of(current));
    }

    private static NotificationOutboxEntity intent(String state, int attemptCount, int dispatchNo) {
        NotificationOutboxEntity intent = mock(NotificationOutboxEntity.class);
        when(intent.id()).thenReturn(INTENT_ID);
        when(intent.eventType()).thenReturn(NotificationEvents.FEEDBACK_REPLIED);
        when(intent.deliveryState()).thenReturn(state);
        when(intent.attemptCount()).thenReturn(attemptCount);
        when(intent.dispatchNo()).thenReturn(dispatchNo);
        return intent;
    }
}
