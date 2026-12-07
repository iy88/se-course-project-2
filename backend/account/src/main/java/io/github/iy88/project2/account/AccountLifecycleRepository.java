package io.github.iy88.project2.account;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.iy88.project2.account.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.AccountSessionIdentity.TeacherQualificationStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class AccountLifecycleRepository {
    private static final String ACCOUNT_FILTER = """
            FROM AccountEntity a
            WHERE (:query IS NULL OR LOCATE(:query, LOWER(a.email)) > 0
                OR LOCATE(:query, LOWER(a.displayName)) > 0)
              AND (:role IS NULL OR a.role = :role)
              AND (:qualification IS NULL OR a.teacherQualificationStatus = :qualification)
              AND (:accountStatus IS NULL OR a.accountStatus = :accountStatus)
            """;
    private final EntityManager em;
    private final JdbcTemplate jdbc;

    AccountLifecycleRepository(EntityManager em, JdbcTemplate jdbc) {
        this.em = em;
        this.jdbc = jdbc;
    }

    void lockEmail(String normalizedEmail) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", row -> null,
                "project2.account.email:" + normalizedEmail);
    }

    void lockAdminSet() {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('project2.account.admin-set', 0))", row -> null);
    }

    Optional<AccountEntity> account(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(AccountEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    Optional<AccountEntity> accountByEmail(String email, boolean lock) {
        return em.createQuery("FROM AccountEntity a WHERE a.email = :email", AccountEntity.class)
                .setParameter("email", email)
                .setLockMode(lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE)
                .getResultList().stream().findFirst();
    }

    Optional<AccountInvitationEntity> openInvitation(String email, boolean lock) {
        return em.createQuery("""
                FROM AccountInvitationEntity i
                WHERE i.email = :email AND i.invitationStatus = 'PENDING'
                """, AccountInvitationEntity.class)
                .setParameter("email", email)
                .setLockMode(lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE)
                .getResultList().stream().findFirst();
    }

    void create(Object entity) {
        em.persist(entity);
        em.flush();
    }

    AccountEntity requireAccount(UUID id, boolean lock) {
        return account(id, lock).orElseThrow(() ->
                new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found."));
    }

    record Search(String query, Role role, TeacherQualificationStatus qualification, AccountStatus accountStatus) {}

    ResultPage<AdminAccount> search(Search search, PageQuery page) {
        String field = switch (page.sortField()) {
            case "displayName" -> "displayName";
            case "createdAt" -> "createdAt";
            default -> "id";
        };
        String order = " ORDER BY a." + field + (page.descending() ? " DESC" : " ASC")
                + ("id".equals(field) ? "" : ", a.id ASC");
        String projection = """
                SELECT NEW io.github.iy88.project2.account.AdminAccountProjection(
                    a.id, a.email, a.displayName, a.role, a.teacherQualificationStatus,
                    a.accountStatus, a.revision, a.createdAt, a.updatedAt)
                """;
        List<AdminAccount> items = filters(em.createQuery(projection + ACCOUNT_FILTER + order,
                AdminAccountProjection.class), search).setFirstResult(page.offset()).setMaxResults(page.size())
                .getResultList().stream().map(AdminAccountProjection::adminView).toList();
        long total = filters(em.createQuery("SELECT COUNT(a) " + ACCOUNT_FILTER, Long.class), search)
                .getSingleResult();
        return new ResultPage<>(items, page.page(), page.size(), total);
    }

    AdminAccount adminView(UUID id) {
        return em.createQuery("""
                SELECT NEW io.github.iy88.project2.account.AdminAccountProjection(
                    a.id, a.email, a.displayName, a.role, a.teacherQualificationStatus,
                    a.accountStatus, a.revision, a.createdAt, a.updatedAt)
                FROM AccountEntity a WHERE a.id = :id
                """, AdminAccountProjection.class).setParameter("id", id).getResultList().stream()
                .findFirst().map(AdminAccountProjection::adminView)
                .orElseThrow(() -> new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found."));
    }

    private static <T> TypedQuery<T> filters(TypedQuery<T> query, Search search) {
        return query.setParameter("query", search.query()).setParameter("role", search.role())
                .setParameter("qualification", search.qualification()).setParameter("accountStatus", search.accountStatus());
    }

    Optional<AccountInvitationEntity> activeInvitation(String email, boolean lock, Instant timestamp) {
        return openInvitation(email, lock).filter(invitation -> invitation.expiresAt().isAfter(timestamp));
    }
}
