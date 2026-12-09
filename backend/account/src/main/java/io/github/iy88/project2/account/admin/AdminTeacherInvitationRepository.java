package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.account.kernel.AccountInvitationEntity;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitation;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitationStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.springframework.stereotype.Repository;

@Repository
public class AdminTeacherInvitationRepository {
    private static final String BASE = " FROM AccountInvitationEntity i WHERE i.role = :teacher";

    private final EntityManager em;

    public AdminTeacherInvitationRepository(EntityManager em) {
        this.em = em;
    }

    public ResultPage<TeacherInvitation> search(TeacherInvitationStatus status, PageQuery page) {
        Instant now = Instant.now();
        String filter = BASE + statusFilter(status);
        String field = switch (page.sortField()) {
            case "email" -> "email";
            case "expiresAt" -> "expiresAt";
            default -> "createdAt";
        };
        String order = " ORDER BY i." + field + (page.descending() ? " DESC" : " ASC")
                + ("createdAt".equals(field) ? "" : ", i.createdAt DESC") + ", i.id ASC";
        List<TeacherInvitation> items = filters(em.createQuery(filter + order, AccountInvitationEntity.class), status,
                now)
                .setFirstResult(page.offset())
                .setMaxResults(page.size())
                .getResultList().stream()
                .map(invitation -> invitation.view(now))
                .toList();
        long total = filters(em.createQuery("SELECT COUNT(i)" + filter, Long.class), status, now).getSingleResult();
        return new ResultPage<>(items, page.page(), page.size(), total);
    }

    private static String statusFilter(TeacherInvitationStatus status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case PENDING -> " AND i.invitationStatus = 'PENDING' AND i.expiresAt > :now";
            case ACCEPTED -> " AND i.invitationStatus = 'ACCEPTED'";
            case CANCELLED -> " AND i.invitationStatus = 'CANCELLED'";
            case EXPIRED -> " AND (i.invitationStatus = 'EXPIRED'"
                    + " OR (i.invitationStatus = 'PENDING' AND i.expiresAt <= :now))";
        };
    }

    private static <T> TypedQuery<T> filters(TypedQuery<T> query, TeacherInvitationStatus status, Instant now) {
        TypedQuery<T> filtered = query.setParameter("teacher", Role.TEACHER);
        return status == TeacherInvitationStatus.PENDING || status == TeacherInvitationStatus.EXPIRED
                ? filtered.setParameter("now", now) : filtered;
    }
}
