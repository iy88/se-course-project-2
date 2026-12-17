package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.IdentityChangeDeliveryEntity.DeliveryExecutionContext;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** A-17 internal read/claim/complete boundary for durable identity change delivery. */
@Service
public class AccountIdentityChangeService {
    public static final Duration DEFAULT_LEASE = Duration.ofMinutes(5);
    private final EntityManager entities;

    public AccountIdentityChangeService(EntityManager entities) {
        this.entities = entities;
    }

    @Transactional(readOnly = true)
    public IdentityChangeView readIdentityChange(UUID changeId, String consumer) {
        IdentityChangeContract.Consumer target = IdentityChangeContract.Consumer.require(consumer);
        IdentityChangeEntity change = entities.find(IdentityChangeEntity.class, changeId);
        IdentityChangeDeliveryEntity delivery = entities.find(IdentityChangeDeliveryEntity.class,
                new IdentityChangeDeliveryKey(changeId, target.code()));
        if (change == null || delivery == null) {
            throw new IllegalArgumentException("Identity change delivery was not found");
        }
        return new IdentityChangeView(change.changeId(), change.accountId(), change.changeType(), change.reason(),
                change.occurredAt(), target.code(), delivery.deliveryStatus(), delivery.dispatchNo(),
                delivery.executionEpoch(), delivery.executionAttemptId(), delivery.attempts(),
                delivery.executionDeadline(), delivery.completedAt(), delivery.lastErrorCode());
    }

    @Transactional(readOnly = true)
    public Optional<IdentityChangeView> findIdentityChange(UUID changeId, String consumer) {
        try {
            return Optional.of(readIdentityChange(changeId, consumer));
        } catch (IllegalArgumentException missing) {
            return Optional.empty();
        }
    }

    @Transactional(readOnly = true)
    public IdentityChangeView readIdentityChange(UUID changeId, IdentityChangeContract.Consumer consumer) {
        return readIdentityChange(changeId, consumer.code());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<DeliveryExecutionContext> beginIdentityChange(UUID changeId, String consumer, int dispatchNo,
            Instant now) {
        requireTransaction();
        IdentityChangeContract.Consumer target = IdentityChangeContract.Consumer.require(consumer);
        if (entities.find(IdentityChangeEntity.class, changeId) == null) {
            return Optional.empty();
        }
        IdentityChangeDeliveryEntity delivery = lockDelivery(changeId, target);
        if (delivery == null) {
            return Optional.empty();
        }
        Instant boundedNow = now.truncatedTo(ChronoUnit.MICROS);
        DeliveryExecutionContext context = delivery.claim(dispatchNo, boundedNow,
                boundedNow.plus(DEFAULT_LEASE));
        if (context == null) {
            return Optional.empty();
        }
        entities.flush();
        return Optional.of(context);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean completeIdentityChange(UUID changeId, String consumer, DeliveryExecutionContext context,
            Instant now) {
        requireTransaction();
        IdentityChangeContract.Consumer target = IdentityChangeContract.Consumer.require(consumer);
        if (context == null || !changeId.equals(context.changeId()) || !target.code().equals(context.consumer())) {
            return false;
        }
        IdentityChangeDeliveryEntity delivery = lockDelivery(changeId, target);
        if (delivery == null) {
            return false;
        }
        boolean completed = delivery.complete(context.dispatchNo(), context.executionEpoch(),
                context.executionAttemptId(), now.truncatedTo(ChronoUnit.MICROS));
        if (completed) {
            entities.flush();
        }
        return completed;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean completeIdentityChange(UUID changeId, String consumer, DeliveryExecutionContext context) {
        return completeIdentityChange(changeId, consumer, context, Instant.now());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean recordIdentityFailure(UUID changeId, String consumer, DeliveryExecutionContext context,
            String errorCode) {
        requireTransaction();
        IdentityChangeContract.Consumer target = IdentityChangeContract.Consumer.require(consumer);
        if (context == null || !changeId.equals(context.changeId()) || !target.code().equals(context.consumer())) {
            return false;
        }
        IdentityChangeDeliveryEntity delivery = lockDelivery(changeId, target);
        return delivery != null && delivery.recordFailure(context.dispatchNo(), context.executionEpoch(),
                context.executionAttemptId(), sanitize(errorCode));
    }

    private IdentityChangeDeliveryEntity lockDelivery(UUID changeId, IdentityChangeContract.Consumer consumer) {
        return entities.find(IdentityChangeDeliveryEntity.class,
                new IdentityChangeDeliveryKey(changeId, consumer.code()), LockModeType.PESSIMISTIC_WRITE);
    }

    private static String sanitize(String errorCode) {
        if (errorCode == null || errorCode.isBlank() || errorCode.length() > 64) {
            return "IDENTITY_CHANGE_DELIVERY_FAILED";
        }
        return errorCode.strip();
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Identity change delivery requires the surrounding transaction");
        }
    }

    public record IdentityChangeView(UUID changeId, UUID accountId, String changeType, String reason,
            Instant occurredAt, String consumer, String deliveryStatus, int dispatchNo, int executionEpoch,
            UUID executionAttemptId, int attempts, Instant executionDeadline, Instant completedAt,
            String lastErrorCode) { }
}
