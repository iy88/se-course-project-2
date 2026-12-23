package io.github.iy88.project2.postgresql;

import java.sql.Timestamp;
import java.time.Instant;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class JpaConsumerReceiptStore implements ConsumerReceiptStore {

    private final EntityManager entities;

    public JpaConsumerReceiptStore(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean completed(ConsumerReceiptKey key) {
        return entities.createQuery("""
                SELECT COUNT(receipt) FROM EventConsumerReceiptEntity receipt
                WHERE receipt.id.eventOrTaskId = :eventOrTaskId
                  AND receipt.id.consumerName = :consumerName AND receipt.id.scopeKey = :scopeKey
                  AND receipt.receiptState = 'COMPLETED'
                """, Long.class)
                .setParameter("eventOrTaskId", key.eventOrTaskId())
                .setParameter("consumerName", key.consumerName())
                .setParameter("scopeKey", key.scopeKey()).getSingleResult() > 0;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
        requireTransaction();
        // The receipt claim is an atomic unique-key insert; JPQL has no ON CONFLICT form.
        return entities.createNativeQuery("""
                INSERT INTO public.event_consumer_receipt (
                    event_or_task_id, consumer_name, scope_key, receipt_state, claimed_at
                ) VALUES (:eventOrTaskId, :consumerName, :scopeKey, 'PROCESSING', :claimedAt)
                ON CONFLICT (event_or_task_id, consumer_name, scope_key) DO NOTHING
                """)
                .setParameter("eventOrTaskId", key.eventOrTaskId())
                .setParameter("consumerName", key.consumerName())
                .setParameter("scopeKey", key.scopeKey())
                .setParameter("claimedAt", Timestamp.from(claimedAt))
                .executeUpdate() == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(ConsumerReceiptKey key) {
        requireTransaction();
        int updated = entities.createQuery("""
                UPDATE EventConsumerReceiptEntity receipt
                SET receipt.receiptState = 'COMPLETED', receipt.completedAt = FUNCTION('clock_timestamp')
                WHERE receipt.id.eventOrTaskId = :eventOrTaskId
                  AND receipt.id.consumerName = :consumerName
                  AND receipt.id.scopeKey = :scopeKey
                  AND receipt.receiptState = 'PROCESSING'
                """)
                .setParameter("eventOrTaskId", key.eventOrTaskId())
                .setParameter("consumerName", key.consumerName())
                .setParameter("scopeKey", key.scopeKey())
                .executeUpdate();
        if (updated != 1) {
            throw new IllegalStateException("Consumer receipt claim was lost before completion");
        }
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Consumer receipt persistence requires the surrounding transaction");
        }
    }
}
