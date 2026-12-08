package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;

import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.springframework.stereotype.Repository;

@Repository
public class AdminAccountRepository {
    private static final String ACCOUNT_FILTER = """
            FROM AccountEntity a
            WHERE (:role IS NULL OR a.role = :role)
              AND (:qualification IS NULL OR a.teacherQualificationStatus = :qualification)
              AND (:accountStatus IS NULL OR a.accountStatus = :accountStatus)
            """;
    private static final String QUERY_FILTER = """
              AND (LOCATE(:query, LOWER(a.email)) > 0
                OR LOCATE(:query, LOWER(a.displayName)) > 0)
            """;
    private final EntityManager em;

    public AdminAccountRepository(EntityManager em) {
        this.em = em;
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
                SELECT NEW io.github.iy88.project2.account.admin.AdminAccountProjection(
                    a.id, a.email, a.displayName, a.role, a.teacherQualificationStatus,
                    a.accountStatus, a.avatarObjectId, a.revision, a.createdAt, a.updatedAt)
                """;
        String filter = ACCOUNT_FILTER + (search.query() == null ? "" : QUERY_FILTER);
        List<AdminAccount> items = filters(em.createQuery(projection + filter + order,
                AdminAccountProjection.class), search).setFirstResult(page.offset()).setMaxResults(page.size())
                .getResultList().stream().map(AdminAccountProjection::adminView).toList();
        long total = filters(em.createQuery("SELECT COUNT(a) " + filter, Long.class), search)
                .getSingleResult();
        return new ResultPage<>(items, page.page(), page.size(), total);
    }

    AdminAccount adminView(UUID id) {
        return em.createQuery("""
                SELECT NEW io.github.iy88.project2.account.admin.AdminAccountProjection(
                    a.id, a.email, a.displayName, a.role, a.teacherQualificationStatus,
                    a.accountStatus, a.avatarObjectId, a.revision, a.createdAt, a.updatedAt)
                FROM AccountEntity a WHERE a.id = :id
                """, AdminAccountProjection.class).setParameter("id", id).getResultList().stream()
                .findFirst().map(AdminAccountProjection::adminView)
                .orElseThrow(() -> new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found."));
    }

    private static <T> TypedQuery<T> filters(TypedQuery<T> query, Search search) {
        TypedQuery<T> filtered = query.setParameter("role", search.role())
                .setParameter("qualification", search.qualification()).setParameter("accountStatus", search.accountStatus());
        return search.query() == null ? filtered : filtered.setParameter("query", search.query());
    }
}
