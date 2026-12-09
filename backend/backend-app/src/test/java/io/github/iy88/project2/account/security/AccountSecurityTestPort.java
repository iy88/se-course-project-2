package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.security.AccountSecurityAccounts;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

final class AccountSecurityTestPort implements AccountSecurityAccounts {
    private final JdbcTemplate jdbc;
    private final Map<String, Invitation> invitations = new HashMap<>();

    AccountSecurityTestPort(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<CredentialState> findByEmail(String email) {
        return select("WHERE email_normalized=?", email);
    }

    @Override
    public Optional<CredentialState> lockByEmail(String email) {
        return select("WHERE email_normalized=? FOR UPDATE", email);
    }

    @Override
    public Optional<CredentialState> lockById(UUID id) {
        return select("WHERE id=? FOR UPDATE", id);
    }

    private Optional<CredentialState> select(String condition, Object value) {
        return jdbc.query("""
                SELECT id,email_normalized,account_status,email_verified_at,credential_version
                FROM public.account
                """ + condition, (row, index) -> new CredentialState(row.getObject("id", UUID.class),
                row.getString("email_normalized"), "ENABLED".equals(row.getString("account_status")),
                row.getTimestamp("email_verified_at") != null, row.getLong("credential_version")), value)
                .stream().findFirst();
    }

    @Override
    public boolean currentPasswordMatches(UUID id, String password) {
        return password.equals(jdbc.queryForObject("SELECT password_hash FROM public.account WHERE id=?",
                String.class, id));
    }

    @Override
    public void changePassword(UUID id, String password) {
        jdbc.update("""
                UPDATE public.account SET password_hash=?,credential_version=credential_version+1,revision=revision+1
                WHERE id=?
                """, password, id);
    }

    @Override
    public void changeEmail(UUID id, String email) {
        jdbc.update("""
                UPDATE public.account SET email_normalized=?,credential_version=credential_version+1,revision=revision+1
                WHERE id=?
                """, email, id);
    }

    void invite(String email, Purpose purpose, UUID id, Instant expiresAt) {
        invitations.put(purpose + ":" + email, new Invitation(id, expiresAt));
    }

    @Override
    public Optional<Invitation> findActiveInvitation(String email, Purpose purpose) {
        return Optional.ofNullable(invitations.get(purpose + ":" + email));
    }

    @Override
    public Optional<Invitation> findRenewableInvitation(String email, Purpose purpose, UUID invitationId,
            Instant now, Instant retainedAfter) {
        var current = invitations.get(purpose + ":" + email);
        return current != null && current.invitationId().equals(invitationId)
                && !current.expiresAt().isAfter(now) && current.expiresAt().isAfter(retainedAfter)
                && findByEmail(email).isEmpty() ? Optional.of(current) : Optional.empty();
    }

    @Override
    public Optional<Invitation> renewExpiredInvitation(String email, Purpose purpose, UUID invitationId,
            Instant now, Instant retainedAfter, Instant expiresAt) {
        String key = purpose + ":" + email;
        var current = findRenewableInvitation(email, purpose, invitationId, now, retainedAfter);
        if (current.isEmpty()) {
            return Optional.empty();
        }
        var renewed = new Invitation(invitationId, expiresAt);
        invitations.put(key, renewed);
        return Optional.of(renewed);
    }

    void cancel(UUID invitationId) {
        invitations.entrySet().removeIf(entry -> entry.getValue().invitationId().equals(invitationId));
    }

    @Override
    public boolean emailUnavailable(String email) {
        return findByEmail(email).isPresent();
    }

    @Override
    public void lockEmail(String email) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 2026))", row -> null, email);
    }
}
