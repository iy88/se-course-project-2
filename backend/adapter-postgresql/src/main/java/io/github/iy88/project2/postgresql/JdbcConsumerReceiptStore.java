package io.github.iy88.project2.postgresql;

import java.sql.Timestamp;
import java.time.Instant;

import io.github.iy88.project2.core.async.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.ConsumerReceiptStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public final class JdbcConsumerReceiptStore implements ConsumerReceiptStore {

    private final JdbcTemplate jdbc;

    public JdbcConsumerReceiptStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
        return jdbc.update("""
                INSERT INTO public.event_consumer_receipt (
                    event_or_task_id, consumer_name, scope_key, receipt_state, claimed_at
                ) VALUES (?, ?, ?, 'PROCESSING', ?)
                ON CONFLICT (event_or_task_id, consumer_name, scope_key) DO NOTHING
                """, key.eventOrTaskId(), key.consumerName(), key.scopeKey(), Timestamp.from(claimedAt)) == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(ConsumerReceiptKey key) {
        int updated = jdbc.update("""
                UPDATE public.event_consumer_receipt
                SET receipt_state = 'COMPLETED', completed_at = clock_timestamp()
                WHERE event_or_task_id = ? AND consumer_name = ? AND scope_key = ?
                  AND receipt_state = 'PROCESSING'
                """, key.eventOrTaskId(), key.consumerName(), key.scopeKey());
        if (updated != 1) {
            throw new IllegalStateException("Consumer receipt claim was lost before completion");
        }
    }
}
