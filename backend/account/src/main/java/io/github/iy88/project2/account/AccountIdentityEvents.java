package io.github.iy88.project2.account;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.iy88.project2.account.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.core.async.MessageEnvelope;
import io.github.iy88.project2.core.async.MessageIntent;
import io.github.iy88.project2.core.async.MessageKind;
import io.github.iy88.project2.core.async.OutboxStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class AccountIdentityEvents {
    private final JdbcTemplate jdbc;
    private final ObjectProvider<OutboxStore> outboxes;

    AccountIdentityEvents(JdbcTemplate jdbc, ObjectProvider<OutboxStore> outboxes) {
        this.jdbc = jdbc;
        this.outboxes = outboxes;
    }

    void statusChange(AccountEntity account, AccountEntity actor, AccountStatus from, String reason, Instant now) {
        jdbc.update("""
                INSERT INTO public.account_status_change
                    (id, account_id, from_account_status, to_account_status, actor_id, actor_role, reason, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), account.id(), from.name(), account.accountStatus().name(), actor.id(),
                actor.role().name(), reason, Timestamp.from(now));
        identityChange(account, "ACCOUNT_" + account.accountStatus().name(), reason, now);
    }

    void identityChange(AccountEntity account, String changeType, String reason, Instant now) {
        OutboxStore outbox = outboxes.getIfAvailable();
        if (outbox == null) {
            throw AccountLifecycleFailure.unavailable();
        }
        UUID epoch = jdbc.query("""
                SELECT recovery_epoch FROM public.async_runtime_state WHERE gate_state = 'OPEN'
                """, (row, index) -> row.getObject(1, UUID.class)).stream().findFirst()
                .orElseThrow(AccountLifecycleFailure::unavailable);
        UUID changeId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.identity_change (change_id, account_id, change_type, reason, occurred_at)
                VALUES (?, ?, ?, ?, ?)
                """, changeId, account.id(), changeType, reason, Timestamp.from(now));
        for (String consumer : List.of("COURSE", "FEEDBACK")) {
            jdbc.update("""
                    INSERT INTO public.identity_change_delivery (change_id, consumer) VALUES (?, ?)
                    """, changeId, consumer);
            String destination = consumer.toLowerCase(java.util.Locale.ROOT);
            var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT, "1", "account",
                    "account", account.id(), account.revision(), changeId, "identity.changed." + destination,
                    "identity.changed." + destination + ".0", 1, changeId.toString(), null, null);
            outbox.persist(new MessageIntent(envelope, changeId + ":" + consumer, now));
        }
    }
}
