package io.github.iy88.project2.account.teacher;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationStatus;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.MyApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class TeacherApplicationRepository {
    private static final String OWN = " WHERE a.account.id = :accountId";
    private static final String QUEUE = " WHERE (:status IS NULL OR a.applicationStatus = :status)";
    private final EntityManager em;

    TeacherApplicationRepository(EntityManager em) {
        this.em = em;
    }

    Optional<UUID> pending(UUID accountId) {
        return em.createQuery("SELECT a.id FROM TeacherApplicationEntity a"
                + OWN + " AND a.applicationStatus = :pending", UUID.class).setParameter("accountId", accountId)
                .setParameter("pending", ApplicationStatus.PENDING).getResultList().stream().findFirst();
    }

    UUID owner(UUID applicationId) {
        return em.createQuery("SELECT a.account.id FROM TeacherApplicationEntity a WHERE a.id = :id", UUID.class)
                .setParameter("id", applicationId).getResultList().stream().findFirst().orElseThrow(
                        TeacherApplicationRepository::missing);
    }

    TeacherApplicationEntity require(UUID id, boolean lock) {
        var entity = em.find(TeacherApplicationEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE);
        if (entity == null) {
            throw missing();
        }
        return entity;
    }

    ResultPage<MyApplication> mine(UUID accountId, PageQuery page) {
        var items = em.createQuery("FROM TeacherApplicationEntity a" + OWN + order(page),
                TeacherApplicationEntity.class).setParameter("accountId", accountId).setFirstResult(page.offset())
                .setMaxResults(page.size()).getResultList().stream().map(TeacherApplicationEntity::myView).toList();
        long count = em.createQuery("SELECT COUNT(a) FROM TeacherApplicationEntity a" + OWN, Long.class)
                .setParameter("accountId", accountId).getSingleResult();
        return new ResultPage<>(items, page.page(), page.size(), count);
    }

    ResultPage<AdminApplication> queue(ApplicationStatus status, PageQuery page) {
        var items = em.createQuery("FROM TeacherApplicationEntity a JOIN FETCH a.account "
                + "LEFT JOIN FETCH a.decider" + QUEUE + order(page), TeacherApplicationEntity.class)
                .setParameter("status", status).setFirstResult(page.offset()).setMaxResults(page.size())
                .getResultList().stream().map(TeacherApplicationEntity::adminView).toList();
        long count = em.createQuery("SELECT COUNT(a) FROM TeacherApplicationEntity a" + QUEUE, Long.class)
                .setParameter("status", status).getSingleResult();
        return new ResultPage<>(items, page.page(), page.size(), count);
    }

    private static String order(PageQuery page) {
        return " ORDER BY a.submittedAt " + (page.descending() ? "DESC" : "ASC") + ", a.id ASC";
    }

    private static AccountLifecycleFailure missing() {
        return new AccountLifecycleFailure(404, "TEACHER_APPLICATION_NOT_FOUND", "Application not found.");
    }
}
