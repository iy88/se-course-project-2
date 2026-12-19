package io.github.iy88.project2.notification;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Writes an intent snapshot and its common outbox dispatch inside the caller's transaction. */
@Service
public class NotificationRegistrationService implements NotificationRegistration {
    private static final int INITIAL_DISPATCH = 1;

    private final NotificationOutboxRepository outbox;
    private final OutboxStore asyncOutbox;
    private final RuntimeStateStore runtime;
    private final Clock clock;

    public NotificationRegistrationService(NotificationOutboxRepository outbox, OutboxStore asyncOutbox,
            RuntimeStateStore runtime, Clock clock) {
        this.outbox = Objects.requireNonNull(outbox);
        this.asyncOutbox = Objects.requireNonNull(asyncOutbox);
        this.runtime = Objects.requireNonNull(runtime);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void register(NotificationIntent intent) {
        requireTransaction();
        NotificationEventCatalog.Normalized normalized = NotificationEventCatalog.normalize(intent);
        Instant registeredAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        UUID intentId = UUID.randomUUID();
        if (!outbox.insertIntent(intentId, normalized, registeredAt)) {
            NotificationOutboxEntity existing = outbox.findBySourceKey(normalized.subjectType(),
                    normalized.subjectId(), normalized.eventKey()).orElseThrow(() ->
                            new IllegalStateException("Notification source key conflict was not persisted"));
            if (!samePayload(existing, normalized)) {
                throw new IllegalStateException("Notification source key was reused with a different payload");
            }
            return;
        }
        UUID recoveryEpoch = runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(() -> new IllegalStateException("Notification delivery runtime is not open"));
        // The common outbox persist emits pg_notify on commit, matching the other outbox publishers.
        MessageEnvelope envelope = NotificationDispatch.envelope(recoveryEpoch, intentId, INITIAL_DISPATCH);
        asyncOutbox.persist(new MessageIntent(envelope,
                NotificationDispatch.dedupeDigest(intentId, INITIAL_DISPATCH), registeredAt));
    }

    private boolean samePayload(NotificationOutboxEntity existing, NotificationEventCatalog.Normalized normalized) {
        if (!existing.eventType().equals(normalized.eventType())
                || !existing.occurredAt().equals(normalized.occurredAt())
                || !Objects.equals(existing.transferId(), normalized.transferId())) {
            return false;
        }
        List<UUID> storedRecipients = outbox.recipientIds(existing.id());
        return storedRecipients.equals(normalized.recipientIds());
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Notification registration requires the caller transaction");
        }
    }
}
