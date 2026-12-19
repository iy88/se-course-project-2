package io.github.iy88.project2.account.kernel;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AccountLifecycleRepository {
    private final EntityManager em;
    private final JdbcTemplate jdbc;

    public AccountLifecycleRepository(EntityManager em, JdbcTemplate jdbc) {
        this.em = em;
        this.jdbc = jdbc;
    }

    public void lockEmail(String normalizedEmail) {
        // Advisory locks serialize account lifecycle writes; JPQL has no transaction-scoped advisory lock.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", row -> null,
                "project2.account.email:" + normalizedEmail);
    }

    public void lockAdminSet() {
        // The fixed admin-set advisory lock has no JPQL equivalent and must span the transaction.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('project2.account.admin-set', 0))", row -> null);
    }

    public Optional<AccountEntity> account(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(AccountEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    public Optional<AccountEntity> accountByEmail(String email, boolean lock) {
        return em.createQuery("FROM AccountEntity a WHERE a.email = :email", AccountEntity.class)
                .setParameter("email", email)
                .setLockMode(lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE)
                .getResultList().stream().findFirst();
    }

    public boolean avatarObjectInUse(UUID avatarObjectId) {
        return !em.createQuery("""
                SELECT account.id FROM AccountEntity account WHERE account.avatarObjectId = :avatarObjectId
                """, UUID.class).setParameter("avatarObjectId", avatarObjectId).setMaxResults(1)
                .getResultList().isEmpty();
    }

    public Optional<AccountInvitationEntity> openInvitation(String email, boolean lock) {
        return em.createQuery("""
                FROM AccountInvitationEntity i
                WHERE i.email = :email AND i.invitationStatus = 'PENDING'
                """, AccountInvitationEntity.class)
                .setParameter("email", email)
                .setLockMode(lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE)
                .getResultList().stream().findFirst();
    }

    public Optional<AccountInvitationEntity> invitation(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(AccountInvitationEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    /** Returns enabled administrators ordered by account id; an empty set is a valid result. */
    public Set<UUID> activeAdministratorIds() {
        return java.util.Collections.unmodifiableSet(new LinkedHashSet<>(em.createQuery("""
                SELECT a.id FROM AccountEntity a
                WHERE a.role = :admin AND a.accountStatus = :enabled
                ORDER BY a.id
                """, UUID.class)
                .setParameter("admin", AccountSessionIdentity.Role.ADMIN)
                .setParameter("enabled", AccountSessionIdentity.AccountStatus.ENABLED)
                .getResultList()));
    }

    /**
     * Projects the immutable address and role without loading the entity, so callers can take the
     * email lock before the first entity read. A managed instance is not refreshed by a later
     * locking find.
     */
    public Optional<InvitationTarget> invitationTarget(UUID id) {
        return em.createQuery("""
                SELECT i.email, i.role
                FROM AccountInvitationEntity i
                WHERE i.id = :id
                """, Object[].class)
                .setParameter("id", id)
                .getResultList().stream().findFirst()
                .map(row -> new InvitationTarget((String) row[0], (AccountSessionIdentity.Role) row[1]));
    }

    public void create(Object entity) {
        em.persist(entity);
        em.flush();
    }

    public AccountEntity requireAccount(UUID id, boolean lock) {
        return account(id, lock).orElseThrow(() ->
                new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found."));
    }

    /**
     * Writes the superseded invitation before its replacement is inserted. A single flush would order
     * the INSERT ahead of this UPDATE, and both rows would be PENDING under the pending-email index.
     */
    public void expireBeforeReplacement(AccountInvitationEntity invitation) {
        invitation.expire();
        em.flush();
    }

    public Optional<AccountInvitationEntity> activeInvitation(String email, boolean lock, Instant timestamp) {
        return openInvitation(email, lock).filter(invitation -> invitation.expiresAt().isAfter(timestamp));
    }

    public Optional<PendingAdminInvitation> nextPendingAdminInvitation() {
        return em.createQuery("""
                SELECT i.id, i.email, i.expiresAt
                FROM AccountInvitationEntity i
                WHERE i.role = :admin AND i.invitationStatus = 'PENDING'
                  AND i.expiresAt > CURRENT_TIMESTAMP AND i.initialDeliveryQueuedAt IS NULL
                ORDER BY i.createdAt, i.id
                """, Object[].class)
                .setParameter("admin", AccountSessionIdentity.Role.ADMIN)
                .setMaxResults(1)
                .getResultList().stream()
                .findFirst()
                .map(row -> new PendingAdminInvitation((UUID) row[0], (String) row[1], (Instant) row[2]));
    }

    public Optional<AccountInvitationEntity> lockPendingAdminInvitation(UUID id) {
        return em.createQuery("""
                FROM AccountInvitationEntity i
                WHERE i.id = :id AND i.role = :admin AND i.invitationStatus = 'PENDING'
                  AND i.expiresAt > CURRENT_TIMESTAMP AND i.initialDeliveryQueuedAt IS NULL
                """, AccountInvitationEntity.class)
                .setParameter("id", id)
                .setParameter("admin", AccountSessionIdentity.Role.ADMIN)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst();
    }

    public record PendingAdminInvitation(UUID id, String email, Instant expiresAt) { }

    public record InvitationTarget(String email, AccountSessionIdentity.Role invitationRole) { }
}
