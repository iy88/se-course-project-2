package io.github.iy88.project2.notification;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Consumer-side atomic inbox fan-out and bounded durable retry bookkeeping. */
@Service
public class NotificationInboxService {
    public static final String CONSUMER_NAME = NotificationRoutes.CONSUMER_NAME;
    public static final String SCOPE_KEY = NotificationRoutes.SCOPE_KEY;
    static final int MAX_ATTEMPTS = 4;
    private static final List<Duration> RETRY_DELAYS = List.of(
            Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15));

    private final NotificationOutboxRepository outbox;
    private final OutboxStore asyncOutbox;
    private final RuntimeStateStore runtime;
    private final Clock clock;

    public NotificationInboxService(NotificationOutboxRepository outbox, OutboxStore asyncOutbox,
            RuntimeStateStore runtime, Clock clock) {
        this.outbox = Objects.requireNonNull(outbox);
        this.asyncOutbox = Objects.requireNonNull(asyncOutbox);
        this.runtime = Objects.requireNonNull(runtime);
        this.clock = Objects.requireNonNull(clock);
    }

    /** Must run inside the transaction that also claims and completes the consumer receipt. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void deliver(UUID intentId, int dispatchNo) {
        requireTransaction();
        NotificationOutboxEntity intent = outbox.lock(intentId)
                .orElseThrow(() -> new IntentNotFoundException(intentId));
        if ("FAILED".equals(intent.deliveryState())) {
            // A failed intent is terminal for normal replay; controlled recovery registers a new round.
            throw new FailedIntentException(intentId);
        }
        if (intent.dispatchNo() != dispatchNo) {
            // Reject superseded or earlier dispatches before they can write inbox rows or complete the root receipt.
            throw new StaleDispatchException(intentId, dispatchNo, intent.dispatchNo());
        }
        if (!"PENDING".equals(intent.deliveryState()) && !"SENT".equals(intent.deliveryState())) {
            throw new IllegalStateException("Unknown notification delivery state");
        }
        List<UUID> recipientIds = outbox.recipientIds(intentId);
        if (recipientIds.isEmpty()) {
            throw new IllegalStateException("Notification intent has no recipients");
        }
        String summary = NotificationEventCatalog.summaryFor(intent.eventType());
        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        for (UUID recipientId : recipientIds) {
            outbox.insertNotification(UUID.randomUUID(), intentId, recipientId, summary, createdAt);
        }
        if ("PENDING".equals(intent.deliveryState())) {
            outbox.markSent(intentId, dispatchNo, createdAt);
        }
    }

    /** Must run inside its own transaction after the failed delivery attempt has rolled back. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean recordFailure(UUID intentId, int failedDispatchNo, String errorCode, UUID failedMessageId) {
        requireTransaction();
        NotificationOutboxEntity intent = outbox.lock(intentId).orElse(null);
        if (intent == null || !"PENDING".equals(intent.deliveryState())
                || intent.dispatchNo() != failedDispatchNo) {
            // Only the current dispatch may advance attempts; replay of an earlier failed delivery is ignored.
            return false;
        }
        int attempt = intent.attemptCount() + 1;
        String diagnosticCode = sanitizeErrorCode(errorCode);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (attempt >= MAX_ATTEMPTS) {
            UUID recoveryEpoch = runtime.current()
                    .map(AsyncRuntimeState::recoveryEpoch)
                    .orElseThrow(() -> new IllegalStateException("Async runtime state is not initialized"));
            outbox.markFailed(intentId, failedDispatchNo, attempt, diagnosticCode);
            outbox.insertDeadLetter(recoveryEpoch, failedMessageId, intentId, diagnosticCode,
                    NotificationDigests.sha256(intentId.toString(), Integer.toString(attempt), diagnosticCode), now);
            return true;
        }
        int nextDispatchNo = failedDispatchNo + 1;
        Instant availableAt = now.plus(RETRY_DELAYS.get(attempt - 1));
        UUID recoveryEpoch = runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(() -> new IllegalStateException("Notification delivery runtime is not open"));
        MessageEnvelope envelope = NotificationDispatch.envelope(recoveryEpoch, intentId, nextDispatchNo);
        asyncOutbox.persist(new MessageIntent(envelope,
                NotificationDispatch.dedupeDigest(intentId, nextDispatchNo), availableAt));
        outbox.markFailureScheduled(intentId, failedDispatchNo, attempt, nextDispatchNo, diagnosticCode);
        return true;
    }

    public static String sanitizeErrorCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NOTIFICATION_DELIVERY_FAILED";
        }
        String trimmed = raw.strip();
        if (trimmed.length() > 64) {
            return "NOTIFICATION_DELIVERY_FAILED";
        }
        return trimmed;
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Notification delivery requires the surrounding transaction");
        }
    }

    /** A message for an intent that no longer exists cannot be repaired by redelivery. */
    public static final class IntentNotFoundException extends RuntimeException {
        public IntentNotFoundException(UUID intentId) {
            super("Notification intent not found: " + intentId);
        }
    }

    /** An earlier dispatch cannot deliver after a newer retry round was scheduled. */
    public static final class StaleDispatchException extends RuntimeException {
        public StaleDispatchException(UUID intentId, int dispatchNo, int currentDispatchNo) {
            super("Notification intent " + intentId + " dispatch " + dispatchNo
                    + " is stale; current dispatch is " + currentDispatchNo);
        }
    }

    /** Normal replay does not process an exhausted failed intent or clear its diagnostics. */
    public static final class FailedIntentException extends RuntimeException {
        public FailedIntentException(UUID intentId) {
            super("Notification intent has exhausted delivery attempts: " + intentId);
        }
    }
}
