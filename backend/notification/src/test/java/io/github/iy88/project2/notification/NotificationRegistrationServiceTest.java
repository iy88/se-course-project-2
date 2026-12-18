package io.github.iy88.project2.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class NotificationRegistrationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-04T12:00:00.123456789Z");
    private static final UUID EPOCH = UUID.randomUUID();
    private static final UUID SUBJECT = UUID.randomUUID();
    private static final UUID RECIPIENT_A = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID RECIPIENT_B = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");

    private final NotificationOutboxRepository repository = mock(NotificationOutboxRepository.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private NotificationRegistrationService service;

    @BeforeEach
    void setUp() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        service = new NotificationRegistrationService(repository, outbox, runtime,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void writesIntentAndOutboxWithIntentIdAsEnvelopeSource() {
        when(repository.insertIntent(any(), any(), any())).thenReturn(true);
        NotificationIntent intent = intent(NotificationEvents.COURSE_TRANSFER_REQUESTED, Set.of(RECIPIENT_B, RECIPIENT_A),
                UUID.randomUUID());

        runInTransaction(() -> service.register(intent));

        ArgumentCaptor<UUID> intentId = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<NotificationEventCatalog.Normalized> normalized =
                ArgumentCaptor.forClass(NotificationEventCatalog.Normalized.class);
        verify(repository).insertIntent(intentId.capture(), normalized.capture(), any());
        assertThat(normalized.getValue().recipientIds()).containsExactly(RECIPIENT_A, RECIPIENT_B);
        assertThat(normalized.getValue().occurredAt()).isEqualTo(Instant.parse("2026-12-04T12:00:00.123456Z"));
        ArgumentCaptor<MessageIntent> message = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outbox).persist(message.capture());
        MessageEnvelope envelope = message.getValue().envelope();
        assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
        assertThat(envelope.producer()).isEqualTo(NotificationRoutes.PRODUCER);
        assertThat(envelope.sourceType()).isEqualTo(NotificationRoutes.SOURCE_TYPE);
        assertThat(envelope.destination()).isEqualTo(NotificationRoutes.EXCHANGE);
        assertThat(envelope.routingKey()).isEqualTo(NotificationRoutes.INBOX_ROUTING_KEY);
        assertThat(envelope.eventOrTaskId()).isEqualTo(intentId.getValue());
        assertThat(envelope.sourceId()).isEqualTo(intentId.getValue());
        assertThat(envelope.sourceVersion()).isEqualTo(1);
        assertThat(envelope.payloadRef()).isEqualTo(intentId.getValue().toString());
        assertThat(envelope.dispatchNo()).isEqualTo(1);
        assertThat(envelope.recoveryEpoch()).isEqualTo(EPOCH);
        assertThat(message.getValue().availableAt())
                .isEqualTo(NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThat(message.getValue().dedupeDigest())
                .isEqualTo(NotificationDispatch.dedupeDigest(intentId.getValue(), 1));
    }

    @Test
    void duplicateRegistrationReturnsForSamePayloadAndRejectsDifferentPayload() {
        when(repository.insertIntent(any(), any(), any())).thenReturn(false);
        NotificationOutboxEntity existing = existing(NotificationEvents.FEEDBACK_REPLIED,
                NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS), null);
        when(repository.findBySourceKey(NotificationEvents.FEEDBACK, SUBJECT, "conclusion:3"))
                .thenReturn(Optional.of(existing));
        when(repository.recipientIds(existing.id())).thenReturn(List.of(RECIPIENT_A, RECIPIENT_B));
        runInTransaction(() -> service.register(new NotificationIntent(NotificationEvents.FEEDBACK, SUBJECT,
                "conclusion:3", NotificationEvents.FEEDBACK_REPLIED, NOW, Set.of(RECIPIENT_B, RECIPIENT_A), null)));
        verify(outbox, never()).persist(any());

        when(repository.recipientIds(existing.id())).thenReturn(List.of(RECIPIENT_B));
        assertThatThrownBy(() -> runInTransaction(() -> service.register(new NotificationIntent(
                NotificationEvents.FEEDBACK, SUBJECT, "conclusion:3", NotificationEvents.FEEDBACK_REPLIED, NOW,
                Set.of(RECIPIENT_A), null))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("different payload");
        verify(outbox, never()).persist(any());
    }

    @Test
    void rejectsMissingTransactionAndUnknownCombinations() {
        NotificationIntent intent = intent(NotificationEvents.FEEDBACK_REPLIED, Set.of(RECIPIENT_A), null);
        assertThatThrownBy(() -> service.register(intent))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transaction");

        assertThatThrownBy(() -> runInTransaction(() -> service.register(new NotificationIntent(
                NotificationEvents.FEEDBACK, SUBJECT, "x", NotificationEvents.COURSE_ASSIGNED, NOW,
                Set.of(RECIPIENT_A), null))))
                .isInstanceOf(IllegalArgumentException.class);
        verify(repository, never()).insertIntent(any(), any(), any());
    }

    @Test
    void duplicateCourseReviewSubmissionRegistrationKeepsOneIntentAndOutbox() {
        when(repository.insertIntent(any(), any(), any())).thenReturn(true, false);
        NotificationOutboxEntity stored = existing(NotificationEvents.COURSE_REVIEW_SUBMITTED,
                NOW.truncatedTo(java.time.temporal.ChronoUnit.MICROS), null);
        when(repository.findBySourceKey(NotificationEvents.COURSE_REVIEW_REQUEST, SUBJECT, "submitted"))
                .thenReturn(Optional.of(stored));
        when(repository.recipientIds(stored.id())).thenReturn(List.of(RECIPIENT_A, RECIPIENT_B));
        NotificationIntent intent = new NotificationIntent(NotificationEvents.COURSE_REVIEW_REQUEST, SUBJECT,
                "submitted", NotificationEvents.COURSE_REVIEW_SUBMITTED, NOW,
                Set.of(RECIPIENT_B, RECIPIENT_A), null);

        runInTransaction(() -> {
            service.register(intent);
            service.register(intent);
        });

        verify(repository, times(2)).insertIntent(any(), any(), any());
        verify(outbox, times(1)).persist(any());
    }

    private static NotificationOutboxEntity existing(String eventType, Instant occurredAt, UUID transferId) {
        NotificationOutboxEntity existing = mock(NotificationOutboxEntity.class);
        when(existing.id()).thenReturn(UUID.randomUUID());
        when(existing.eventType()).thenReturn(eventType);
        when(existing.occurredAt()).thenReturn(occurredAt);
        when(existing.transferId()).thenReturn(transferId);
        return existing;
    }

    private static NotificationIntent intent(String eventType, Set<UUID> recipients, UUID transferId) {
        return new NotificationIntent(NotificationEvents.COURSE_MAINTENANCE_ITEM, SUBJECT, "history:3", eventType,
                NOW, recipients, transferId);
    }

    private static void runInTransaction(Runnable work) {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            work.run();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
}
