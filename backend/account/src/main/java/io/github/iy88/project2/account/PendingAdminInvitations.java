package io.github.iy88.project2.account;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import io.github.iy88.project2.account.AccountEmailCodes.Purpose;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PendingAdminInvitations {
    private final JdbcTemplate jdbc;
    private final AccountLifecycleRepository accounts;
    private final ObjectProvider<AccountEmailCodes> codes;

    PendingAdminInvitations(JdbcTemplate jdbc, AccountLifecycleRepository accounts, ObjectProvider<AccountEmailCodes> codes) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.codes = codes;
    }

    @Transactional
    public void enqueueOne() {
        AccountEmailCodes port = codes.getIfAvailable();
        if (port == null) {
            return;
        }
        var next = jdbc.query("""
                SELECT id, email_normalized, expires_at FROM public.account_invitation
                WHERE role = 'ADMIN' AND invitation_status = 'PENDING' AND expires_at > CURRENT_TIMESTAMP
                  AND initial_delivery_queued_at IS NULL
                ORDER BY created_at, id
                LIMIT 1
                """, (row, index) -> new Pending(row.getObject("id", UUID.class), row.getString("email_normalized"),
                row.getTimestamp("expires_at").toInstant())).stream().findFirst();
        next.ifPresent(invitation -> {
            accounts.lockEmail(invitation.email());
            boolean remainsPending = !jdbc.query("""
                    SELECT id FROM public.account_invitation
                    WHERE id = ? AND invitation_status = 'PENDING' AND expires_at > CURRENT_TIMESTAMP
                      AND initial_delivery_queued_at IS NULL
                    FOR UPDATE SKIP LOCKED
                    """, (row, index) -> row.getObject(1, UUID.class), invitation.id()).isEmpty();
            if (!remainsPending) {
                return;
            }
            port.initialInvitation(invitation.email(), Purpose.INVITE_ADMIN, invitation.id(), invitation.expiresAt());
            jdbc.update("""
                    UPDATE public.account_invitation SET initial_delivery_queued_at = ? WHERE id = ?
                    """, Timestamp.from(Instant.now()), invitation.id());
        });
    }

    private record Pending(UUID id, String email, Instant expiresAt) {}
}
