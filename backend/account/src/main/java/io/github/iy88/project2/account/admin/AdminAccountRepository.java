package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;

import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.springframework.stereotype.Repository;

@Repository
public class AdminAccountRepository {
    private static final String ACCOUNT_FILTER = """
            FROM AccountEntity a LEFT JOIN QuotaSnapshot q ON q.id = a.id
            WHERE (:role IS NULL OR a.role = :role)
              AND (:qualification IS NULL OR a.teacherQualificationStatus = :qualification)
              AND (:accountStatus IS NULL OR a.accountStatus = :accountStatus)
              AND (:quotaState IS NULL OR q.quotaState = :quotaState)
              AND (:active IS NULL OR q.activeWindow = :active)
            """;
    private static final String QUERY_FILTER = """
              AND (LOWER(a.email) LIKE :query ESCAPE '!'
                OR LOWER(a.displayName) LIKE :query ESCAPE '!')
            """;
    private final EntityManager em;

    public AdminAccountRepository(EntityManager em) {
        this.em = em;
    }

    record Search(String query, Role role, TeacherQualificationStatus qualification, AccountStatus accountStatus,
            QuotaState quotaState, Boolean active) {}

    ResultPage<AdminAccount> search(Search search, PageQuery page) {
        String field = switch (page.sortField()) {
            case "displayName" -> "a.displayName";
            case "createdAt" -> "a.createdAt";
            case "lastActivityAt" -> "q.lastConsumedAt";
            case "sevenDayUsed" -> "q.weekUsed";
            case "fiveHourUsed" -> "q.shortUsed";
            default -> "a.id";
        };
        String order = " ORDER BY " + field + (page.descending() ? " DESC" : " ASC")
                + ("a.id".equals(field) ? "" : " NULLS LAST, a.id ASC");
        String projection = """
                SELECT NEW io.github.iy88.project2.account.admin.AdminAccountProjection(
                    a.id, a.email, a.displayName, a.role, a.teacherQualificationStatus,
                    a.accountStatus, a.avatarObjectId, a.revision, a.createdAt, a.updatedAt, q)
                """;
        String filter = ACCOUNT_FILTER + (search.query() == null ? "" : QUERY_FILTER);
        List<AdminAccount> items = filters(em.createQuery(projection + filter + order,
                AdminAccountProjection.class), search).setFirstResult(page.offset()).setMaxResults(page.size())
                .getResultList().stream().map(AdminAccountProjection::adminView).toList();
        long total = filters(em.createQuery("SELECT COUNT(a) " + filter, Long.class), search)
                .getSingleResult();
        return new ResultPage<>(items, page.page(), page.size(), total);
    }

    public AdminAccount adminView(UUID id) {
        return em.createQuery("""
                SELECT NEW io.github.iy88.project2.account.admin.AdminAccountProjection(
                    a.id, a.email, a.displayName, a.role, a.teacherQualificationStatus,
                    a.accountStatus, a.avatarObjectId, a.revision, a.createdAt, a.updatedAt, q)
                FROM AccountEntity a LEFT JOIN QuotaSnapshot q ON q.id = a.id WHERE a.id = :id
                """, AdminAccountProjection.class).setParameter("id", id).getResultList().stream()
                .findFirst().map(AdminAccountProjection::adminView)
                .orElseThrow(() -> new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found."));
    }

    private static <T> TypedQuery<T> filters(TypedQuery<T> query, Search search) {
        TypedQuery<T> filtered = query.setParameter("role", search.role())
                .setParameter("qualification", search.qualification()).setParameter("accountStatus", search.accountStatus())
                .setParameter("quotaState", search.quotaState()).setParameter("active", search.active());
        if (search.query() == null) {
            return filtered;
        }
        String literal = search.query().replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return filtered.setParameter("query", "%" + literal + "%");
    }
}
