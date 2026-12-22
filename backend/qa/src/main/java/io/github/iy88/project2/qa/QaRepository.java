package io.github.iy88.project2.qa;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** JPQL reads and writes for the QA session aggregate. */
@Repository
class QaRepository {
    private final EntityManager em;

    QaRepository(EntityManager em) {
        this.em = em;
    }

    Optional<QaSessionEntity> findSession(UUID sessionId) {
        return Optional.ofNullable(em.find(QaSessionEntity.class, sessionId));
    }

    Optional<QaSessionEntity> findSessionForUpdate(UUID sessionId) {
        QaSessionEntity session = em.find(QaSessionEntity.class, sessionId);
        if (session != null && em.getLockMode(session) != LockModeType.PESSIMISTIC_WRITE) {
            // Locking a managed entity alone would retain the state read before a competing commit.
            em.refresh(session, LockModeType.PESSIMISTIC_WRITE);
        }
        return Optional.ofNullable(session);
    }

    Optional<QaSessionEntity> findSessionShared(UUID sessionId) {
        return Optional.ofNullable(em.find(QaSessionEntity.class, sessionId,
                LockModeType.PESSIMISTIC_READ));
    }

    void addSession(QaSessionEntity session) {
        em.persist(session);
        em.flush();
    }

    List<QaSessionEntity> ownedSessions(UUID ownerId, long offset, int size) {
        return em.createQuery("SELECT s FROM QaSessionEntity s WHERE s.ownerId = :ownerId"
                        + " AND s.deletedAt IS NULL AND EXISTS (SELECT q.id FROM QaQuestionVersionEntity q"
                        + " WHERE q.sessionId = s.id AND q.deletedAt IS NULL)"
                        + " ORDER BY s.lastActivityAt DESC, s.id DESC", QaSessionEntity.class)
                .setParameter("ownerId", ownerId)
                .setFirstResult(Math.toIntExact(offset))
                .setMaxResults(size)
                .getResultList();
    }

    long ownedSessionCount(UUID ownerId) {
        return em.createQuery("SELECT COUNT(s) FROM QaSessionEntity s WHERE s.ownerId = :ownerId"
                        + " AND s.deletedAt IS NULL AND EXISTS (SELECT q.id FROM QaQuestionVersionEntity q"
                        + " WHERE q.sessionId = s.id AND q.deletedAt IS NULL)", Long.class)
                .setParameter("ownerId", ownerId)
                .getSingleResult();
    }

    Optional<QaQuestionVersionEntity> firstQuestion(UUID sessionId) {
        return em.createQuery("SELECT q FROM QaQuestionVersionEntity q WHERE q.sessionId = :sessionId"
                        + " AND q.deletedAt IS NULL ORDER BY q.createdAt, q.id", QaQuestionVersionEntity.class)
                .setParameter("sessionId", sessionId)
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    Optional<QaQuestionVersionEntity> findQuestion(UUID sessionId, UUID questionVersionId) {
        return Optional.ofNullable(em.find(QaQuestionVersionEntity.class, questionVersionId))
                .filter(question -> question.sessionId.equals(sessionId));
    }

    Optional<QaQuestionVersionEntity> findQuestionIncludingDeleted(UUID sessionId,
            UUID questionVersionId) {
        QaQuestionVersionEntity question = em.find(QaQuestionVersionEntity.class, questionVersionId);
        return question != null && question.sessionId.equals(sessionId)
                ? Optional.of(question) : Optional.empty();
    }

    List<QaQuestionVersionEntity> questionsByIds(Collection<UUID> questionVersionIds) {
        if (questionVersionIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT q FROM QaQuestionVersionEntity q WHERE q.id IN :ids"
                        + " ORDER BY q.createdAt, q.id", QaQuestionVersionEntity.class)
                .setParameter("ids", questionVersionIds)
                .getResultList();
    }

    List<QaQuestionVersionEntity> questionsByLogicalIds(UUID sessionId,
            Collection<UUID> questionIds) {
        if (questionIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT q FROM QaQuestionVersionEntity q WHERE q.sessionId = :sessionId"
                        + " AND q.questionId IN :questionIds AND q.deletedAt IS NULL"
                        + " ORDER BY q.questionId, q.versionNo", QaQuestionVersionEntity.class)
                .setParameter("sessionId", sessionId)
                .setParameter("questionIds", questionIds)
                .getResultList();
    }

    List<QaQuestionVersionEntity> childQuestions(UUID sessionId, Collection<UUID> parentAnswerIds) {
        if (parentAnswerIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT q FROM QaQuestionVersionEntity q"
                        + " WHERE q.sessionId = :sessionId AND q.parentAnswerId IN :parentAnswerIds"
                        + " ORDER BY q.createdAt, q.id",
                        QaQuestionVersionEntity.class)
                .setParameter("sessionId", sessionId)
                .setParameter("parentAnswerIds", parentAnswerIds)
                .getResultList();
    }

    int maxQuestionVersionNo(UUID sessionId, UUID questionId) {
        Integer max = em.createQuery("SELECT MAX(q.versionNo) FROM QaQuestionVersionEntity q"
                        + " WHERE q.sessionId = :sessionId AND q.questionId = :questionId", Integer.class)
                .setParameter("sessionId", sessionId)
                .setParameter("questionId", questionId)
                .getSingleResult();
        return max == null ? 0 : max;
    }

    void addQuestion(QaQuestionVersionEntity question) {
        em.persist(question);
    }

    void addAnswer(QaAnswerVersionEntity answer) {
        em.persist(answer);
    }

    Optional<QaAnswerVersionEntity> findAnswer(UUID sessionId, UUID answerVersionId) {
        return Optional.ofNullable(em.find(QaAnswerVersionEntity.class, answerVersionId))
                .filter(answer -> answer.sessionId.equals(sessionId));
    }

    Optional<QaAnswerVersionEntity> findAnswerById(UUID answerVersionId) {
        return Optional.ofNullable(em.find(QaAnswerVersionEntity.class, answerVersionId));
    }

    Optional<UUID> findAnswerSessionId(UUID answerVersionId) {
        if (answerVersionId == null) {
            return Optional.empty();
        }
        return em.createQuery("SELECT a.sessionId FROM QaAnswerVersionEntity a WHERE a.id = :id",
                        UUID.class)
                .setParameter("id", answerVersionId)
                .getResultList().stream().findFirst();
    }

    Optional<QaAnswerVersionEntity> findAnswerIncludingDeleted(UUID sessionId, UUID answerVersionId) {
        QaAnswerVersionEntity answer = em.find(QaAnswerVersionEntity.class, answerVersionId);
        return answer != null && answer.sessionId.equals(sessionId)
                ? Optional.of(answer) : Optional.empty();
    }

    List<QaAnswerVersionEntity> answersByQuestion(UUID questionVersionId) {
        return em.createQuery("SELECT a FROM QaAnswerVersionEntity a WHERE a.questionVersionId = :questionId"
                        + " AND a.deletedAt IS NULL ORDER BY a.versionNo, a.id", QaAnswerVersionEntity.class)
                .setParameter("questionId", questionVersionId)
                .getResultList();
    }

    List<QaAnswerVersionEntity> answersByQuestionIncludingDeleted(UUID questionVersionId) {
        return em.createQuery("SELECT a FROM QaAnswerVersionEntity a WHERE a.questionVersionId = :questionId"
                        + " ORDER BY a.versionNo, a.id", QaAnswerVersionEntity.class)
                .setParameter("questionId", questionVersionId)
                .getResultList();
    }

    List<QaAnswerVersionEntity> answersByIds(Collection<UUID> answerVersionIds) {
        if (answerVersionIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT a FROM QaAnswerVersionEntity a WHERE a.id IN :ids"
                        + " ORDER BY a.questionVersionId, a.versionNo", QaAnswerVersionEntity.class)
                .setParameter("ids", answerVersionIds)
                .getResultList();
    }

    List<QaAnswerVersionEntity> answersByQuestionVersions(Collection<UUID> questionVersionIds) {
        if (questionVersionIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT a FROM QaAnswerVersionEntity a"
                        + " WHERE a.questionVersionId IN :questionIds ORDER BY a.versionNo, a.id",
                        QaAnswerVersionEntity.class)
                .setParameter("questionIds", questionVersionIds)
                .getResultList();
    }

    int maxAnswerVersionNo(UUID questionVersionId) {
        Integer max = em.createQuery("SELECT MAX(a.versionNo) FROM QaAnswerVersionEntity a"
                        + " WHERE a.questionVersionId = :questionId", Integer.class)
                .setParameter("questionId", questionVersionId)
                .getSingleResult();
        return max == null ? 0 : max;
    }

    void addAttachment(QaQuestionAttachmentEntity binding) {
        em.persist(binding);
    }

    List<QaQuestionAttachmentEntity> attachments(Collection<UUID> questionVersionIds) {
        if (questionVersionIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT a FROM QaQuestionAttachmentEntity a"
                        + " WHERE a.questionVersionId IN :ids ORDER BY a.questionVersionId, a.ordinal",
                        QaQuestionAttachmentEntity.class)
                .setParameter("ids", questionVersionIds)
                .getResultList();
    }

    Optional<QaQuestionActivityEntity> activityByEventId(UUID eventId) {
        return Optional.ofNullable(em.find(QaQuestionActivityEntity.class, eventId));
    }

    void addActivity(QaQuestionActivityEntity activity) {
        em.persist(activity);
    }

    List<QaQuestionActivityEntity> activities(UUID sessionId) {
        return em.createQuery("SELECT a FROM QaQuestionActivityEntity a WHERE a.sessionId = :sessionId"
                        + " ORDER BY a.occurredAt, a.eventId", QaQuestionActivityEntity.class)
                .setParameter("sessionId", sessionId)
                .getResultList();
    }

    Optional<QaFeedbackEvidenceEntity> findEvidence(UUID feedbackId) {
        return Optional.ofNullable(em.find(QaFeedbackEvidenceEntity.class, feedbackId));
    }

    void addEvidence(QaFeedbackEvidenceEntity evidence) {
        em.persist(evidence);
    }

    void flush() {
        em.flush();
    }
}
