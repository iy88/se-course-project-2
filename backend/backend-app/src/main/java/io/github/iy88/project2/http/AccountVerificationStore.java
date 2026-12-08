package io.github.iy88.project2.http;

import io.github.iy88.project2.account.AccountEmailCodes.Purpose;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class AccountVerificationStore {
    private static final String ACTIVE = "consumed_at IS NULL AND revoked_at IS NULL AND expires_at > ?";
    private final JdbcTemplate jdbc;

    AccountVerificationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void lockRequest(String scope, String operation, String digest) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 3056729))",
                result -> null, scope + ":" + operation + ":" + digest);
    }

    void retire(String scope, Instant now) {
        jdbc.update("""
                UPDATE public.account_email_verification SET revoked_at = ?, protected_code = NULL
                WHERE operation_scope = ? AND consumed_at IS NULL AND revoked_at IS NULL
                """, ts(now), scope);
    }

    void create(Code issue, String protectedCode, Instant now) {
        jdbc.update("""
                INSERT INTO public.account_email_verification
                  (id,email_normalized,purpose,operation_scope,invitation_id,account_id,credential_version,
                   pair_id,side,entry_digest,code_digest,protected_code,expires_at,next_delivery_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, issue.id(), issue.email(), issue.purpose().name(), issue.scope(), issue.invitationId(),
                issue.accountId(), issue.credentialVersion(), issue.pair(), issue.side(), issue.entryDigest(),
                issue.digest(), protectedCode, ts(issue.expiresAt()), ts(now));
    }

    Optional<Code> read(UUID id, Instant now) {
        return jdbc.query("SELECT * FROM public.account_email_verification WHERE id=? AND " + ACTIVE,
                AccountVerificationStore::code, id, ts(now)).stream().findFirst();
    }

    Optional<Code> lock(UUID id, Instant now) {
        return jdbc.query("SELECT * FROM public.account_email_verification WHERE id=? AND " + ACTIVE + " FOR UPDATE",
                AccountVerificationStore::code, id, ts(now)).stream().findFirst();
    }

    Optional<Code> current(String scope, Instant now) {
        return jdbc.query("SELECT * FROM public.account_email_verification WHERE operation_scope=? AND " + ACTIVE,
                AccountVerificationStore::code, scope, ts(now)).stream().findFirst();
    }

    Optional<Code> invitation(String digest, Instant now) {
        return jdbc.query("""
                SELECT * FROM public.account_email_verification
                WHERE code_digest=? AND purpose IN ('INVITE_TEACHER', 'INVITE_ADMIN') AND
                """ + ACTIVE, AccountVerificationStore::code, digest, ts(now)).stream().findFirst();
    }

    void incrementFailures(UUID id, Instant now) {
        jdbc.update("""
                UPDATE public.account_email_verification SET failed_attempts = failed_attempts + 1,
                  protected_code = CASE WHEN failed_attempts = 4 THEN NULL ELSE protected_code END
                WHERE id=? AND failed_attempts < 5 AND """ + " " + ACTIVE, id, ts(now));
    }

    void consume(UUID id, String entryDigest, Instant now) {
        if (jdbc.update("""
                UPDATE public.account_email_verification SET consumed_at=?, protected_code=NULL,
                  entry_digest=coalesce(entry_digest,?)
                WHERE id=? AND failed_attempts < 5 AND """ + " " + ACTIVE, ts(now), entryDigest, id, ts(now)) != 1) {
            throw AccountSecurityFailures.result(AccountSecurityFailures.BAD_CODE);
        }
    }

    Optional<Outcome> replay(String scope, String operation, String key, String fingerprint, Instant now) {
        jdbc.update("""
                DELETE FROM public.account_security_request
                WHERE request_scope=? AND operation=? AND key_digest=? AND expires_at <= ?
                """, scope, operation, key, ts(now));
        return jdbc.query("""
                SELECT input_digest,first_id,second_id,verification_expires_at,error_code
                FROM public.account_security_request
                WHERE request_scope=? AND operation=? AND key_digest=?
                """, (row, index) -> {
            if (!EntryTokenCodec.same(row.getString("input_digest"), fingerprint)) {
                throw AccountSecurityFailures.result("IDEMPOTENCY_CONFLICT");
            }
            return new Outcome(uuid(row, "first_id"), uuid(row, "second_id"),
                    instant(row, "verification_expires_at"), row.getString("error_code"));
        }, scope, operation, key).stream().findFirst();
    }

    void remember(String scope, String operation, String key, String fingerprint, Outcome result, Instant now) {
        jdbc.update("""
                INSERT INTO public.account_security_request
                (request_scope, operation, key_digest, input_digest, first_id, second_id, verification_expires_at,
                 error_code, expires_at) VALUES (?,?,?,?,?,?,?,?,?)
                """, scope, operation, key, fingerprint, result.first(), result.second(), ts(result.expiresAt()),
                result.error(), ts(now.plusSeconds(86_400)));
    }

    void audit(UUID id, String operation, Instant now) {
        jdbc.update("""
                INSERT INTO public.account_security_audit (id,account_id,security_operation,created_at)
                VALUES (?,?,?,?)
                """, UUID.randomUUID(), id, operation, ts(now));
    }

    Optional<Delivery> claimDelivery(UUID id, Instant now, UUID attempt) {
        return jdbc.query("""
                UPDATE public.account_email_verification SET delivery_attempt_id=?,
                    delivery_deadline=least(expires_at,?), delivery_attempts=delivery_attempts+1
                WHERE id=? AND protected_code IS NOT NULL AND consumed_at IS NULL AND revoked_at IS NULL
                  AND expires_at > ? AND next_delivery_at <= ? AND delivery_attempts < 3
                  AND (delivery_deadline IS NULL OR delivery_deadline <= ?)
                RETURNING id,email_normalized,purpose,protected_code,delivery_attempts,expires_at
                """, (row, index) -> new Delivery(uuid(row, "id"), row.getString("email_normalized"),
                Purpose.valueOf(row.getString("purpose")), row.getString("protected_code"),
                row.getInt("delivery_attempts"), instant(row, "expires_at")),
                attempt, ts(now.plusSeconds(60)), id, ts(now), ts(now), ts(now)).stream().findFirst();
    }

    boolean deliveryInFlight(UUID id, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM public.account_email_verification
                   WHERE id=? AND delivery_deadline>? AND protected_code IS NOT NULL
                     AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at>?)
                """, Boolean.class, id, ts(now), ts(now)));
    }

    boolean mayDeliver(UUID id, UUID attempt, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM public.account_email_verification
                   WHERE id=? AND delivery_attempt_id=? AND delivery_deadline>?
                     AND protected_code IS NOT NULL AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at>?)
                """, Boolean.class, id, attempt, ts(now), ts(now)));
    }

    boolean finishDelivery(UUID id, UUID attempt, boolean sent, Instant now) {
        return jdbc.update("""
                UPDATE public.account_email_verification SET delivered_at=?,
                    protected_code=CASE WHEN ? OR delivery_attempts >= 3 THEN NULL ELSE protected_code END,
                    delivery_attempt_id=NULL, delivery_deadline=NULL, next_delivery_at=?
                WHERE id=? AND delivery_attempt_id=? AND delivery_deadline>?
                  AND consumed_at IS NULL AND revoked_at IS NULL
                """, sent ? ts(now) : null, sent, ts(now.plusSeconds(30)), id, attempt, ts(now)) == 1;
    }

    void cleanExpired(Instant now) {
        jdbc.update("""
                UPDATE public.account_email_verification SET protected_code=NULL
                WHERE protected_code IS NOT NULL AND (expires_at <= ?
                   OR (delivery_attempts >= 3 AND delivery_deadline <= ?))
                """, ts(now), ts(now));
        jdbc.update("DELETE FROM public.account_security_request WHERE expires_at<=?", ts(now));
        jdbc.update("DELETE FROM public.account_email_verification WHERE expires_at<=?", ts(now.minusSeconds(86_400)));
    }

    private static Code code(ResultSet row, int index) throws SQLException {
        return new Code(uuid(row, "id"), row.getString("email_normalized"), Purpose.valueOf(row.getString("purpose")),
                row.getString("operation_scope"), uuid(row, "invitation_id"), uuid(row, "account_id"),
                row.getObject("credential_version", Long.class), uuid(row, "pair_id"), row.getString("side"),
                row.getString("entry_digest"), row.getString("code_digest"), instant(row, "expires_at"),
                row.getInt("failed_attempts"));
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }

    private static Timestamp ts(Instant time) {
        return time == null ? null : Timestamp.from(time);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    record Code(UUID id, String email, Purpose purpose, String scope, UUID invitationId, UUID accountId,
            Long credentialVersion, UUID pair, String side, String entryDigest, String digest, Instant expiresAt,
            int failedAttempts) { }

    record Outcome(UUID first, UUID second, Instant expiresAt, String error) {
        static Outcome success() {
            return new Outcome(null, null, null, null);
        }

        static Outcome failure(String code) {
            return new Outcome(null, null, null, code);
        }
    }

    record Delivery(UUID id, String email, Purpose purpose, String protectedCode, int attempts, Instant expiresAt) { }
}
