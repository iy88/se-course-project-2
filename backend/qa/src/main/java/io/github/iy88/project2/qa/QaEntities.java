package io.github.iy88.project2.qa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** QA session tables. Enum-like columns stay text so migration checks remain authoritative. */
final class QaEntities {
    private QaEntities() {
    }
}

@Entity
@Table(name = "qa_session", schema = "public")
class QaSessionEntity {
    @Id
    UUID id;
    @Column(name = "generated_title")
    String generatedTitle;
    @Column(name = "title_question_id")
    UUID titleQuestionId;
    @Column(name = "owner_id")
    UUID ownerId;
    @Column(name = "origin_type")
    String originType;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "origin_snapshot")
    String originSnapshot;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "section_id")
    UUID sectionId;
    @Column(name = "material_version_id")
    UUID materialVersionId;
    @Column(name = "active_answer_id")
    UUID activeAnswerId;
    @Column(name = "history_revision")
    long historyRevision;
    @Column(name = "last_message_delete_revision")
    long lastMessageDeleteRevision;
    @Column(name = "stream_seq")
    long streamSeq;
    @Column(name = "last_activity_at")
    Instant lastActivityAt;
    @Column(name = "archived_at")
    Instant archivedAt;
    @Column(name = "archive_reason")
    String archiveReason;
    @Column(name = "deleted_at")
    Instant deletedAt;

    protected QaSessionEntity() {
    }

    static QaSessionEntity create(UUID id, UUID ownerId, String originType, String originSnapshot,
            UUID courseId, UUID sectionId, UUID materialVersionId, Instant now) {
        QaSessionEntity session = new QaSessionEntity();
        session.id = id;
        session.ownerId = ownerId;
        session.originType = originType;
        session.originSnapshot = originSnapshot;
        session.courseId = courseId;
        session.sectionId = sectionId;
        session.materialVersionId = materialVersionId;
        session.historyRevision = 0;
        session.lastMessageDeleteRevision = 0;
        session.streamSeq = 0;
        session.lastActivityAt = now;
        return session;
    }

    void touch(Instant now) {
        this.lastActivityAt = now;
    }

    long advanceHistory(Instant now) {
        this.historyRevision += 1;
        this.lastActivityAt = now;
        return this.historyRevision;
    }

    long nextStreamSeq() {
        this.streamSeq += 1;
        return this.streamSeq;
    }

    void archive(Instant now, String reason) {
        this.archivedAt = now;
        this.archiveReason = reason;
    }

    void markDeleted(Instant now) {
        this.deletedAt = now;
    }

    void advanceMessageDelete(long revision, Instant now) {
        this.lastMessageDeleteRevision = revision;
        this.lastActivityAt = now;
    }

    boolean ownedBy(UUID actorId) {
        return Objects.equals(ownerId, actorId);
    }
}

@Entity
@Table(name = "qa_question_version", schema = "public")
class QaQuestionVersionEntity {
    @Id
    UUID id;
    @Column(name = "session_id")
    UUID sessionId;
    @Column(name = "question_id")
    UUID questionId;
    @Column(name = "version_no")
    int versionNo;
    @Column(name = "parent_answer_id")
    UUID parentAnswerId;
    @Column(name = "prompt_markdown")
    String promptMarkdown;
    @Column(name = "created_at")
    Instant createdAt;
    @Column(name = "deleted_at")
    Instant deletedAt;

    protected QaQuestionVersionEntity() {
    }

    static QaQuestionVersionEntity create(UUID id, UUID sessionId, UUID questionId, int versionNo,
            UUID parentAnswerId, String promptMarkdown, Instant now) {
        QaQuestionVersionEntity question = new QaQuestionVersionEntity();
        question.id = id;
        question.sessionId = sessionId;
        question.questionId = questionId;
        question.versionNo = versionNo;
        question.parentAnswerId = parentAnswerId;
        question.promptMarkdown = promptMarkdown;
        question.createdAt = now;
        return question;
    }

    boolean deleted() {
        return deletedAt != null;
    }
}

@Entity
@Table(name = "qa_answer_version", schema = "public")
class QaAnswerVersionEntity {
    @Id
    UUID id;
    @Column(name = "session_id")
    UUID sessionId;
    @Column(name = "question_version_id")
    UUID questionVersionId;
    @Column(name = "version_no")
    int versionNo;
    @Column(name = "state")
    String state;
    @Column(name = "failure_code")
    String failureCode;
    @Column(name = "created_at")
    Instant createdAt;
    @Column(name = "ended_at")
    Instant endedAt;
    @Column(name = "deleted_at")
    Instant deletedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "course_evidence", insertable = false, updatable = false)
    String courseEvidence;

    protected QaAnswerVersionEntity() {
    }

    static QaAnswerVersionEntity create(UUID id, UUID sessionId, UUID questionVersionId,
            int versionNo, Instant now) {
        QaAnswerVersionEntity answer = new QaAnswerVersionEntity();
        answer.id = id;
        answer.sessionId = sessionId;
        answer.questionVersionId = questionVersionId;
        answer.versionNo = versionNo;
        answer.state = "QUEUED";
        answer.createdAt = now;
        return answer;
    }

    boolean deleted() {
        return deletedAt != null;
    }

    boolean terminal() {
        return "COMPLETED".equals(state) || "FAILED".equals(state);
    }

    boolean processing() {
        return "QUEUED".equals(state) || "RUNNING".equals(state);
    }
}

@Entity
@Table(name = "qa_question_attachment", schema = "public")
@IdClass(QaQuestionAttachmentEntity.Key.class)
class QaQuestionAttachmentEntity {
    @Id
    @Column(name = "question_version_id")
    UUID questionVersionId;
    @Id
    @Column(name = "ordinal")
    int ordinal;
    @Column(name = "session_id")
    UUID sessionId;
    @Column(name = "attachment_id")
    UUID attachmentId;

    protected QaQuestionAttachmentEntity() {
    }

    static QaQuestionAttachmentEntity create(UUID sessionId, UUID questionVersionId, UUID attachmentId,
            int ordinal) {
        QaQuestionAttachmentEntity binding = new QaQuestionAttachmentEntity();
        binding.sessionId = sessionId;
        binding.questionVersionId = questionVersionId;
        binding.attachmentId = attachmentId;
        binding.ordinal = ordinal;
        return binding;
    }

    static final class Key implements Serializable {
        private static final long serialVersionUID = 1L;
        UUID questionVersionId;
        int ordinal;

        Key() {
        }

        Key(UUID questionVersionId, int ordinal) {
            this.questionVersionId = questionVersionId;
            this.ordinal = ordinal;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key key)) {
                return false;
            }
            return ordinal == key.ordinal && Objects.equals(questionVersionId, key.questionVersionId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(questionVersionId, ordinal);
        }
    }
}

@Entity
@Table(name = "qa_question_activity", schema = "public")
class QaQuestionActivityEntity {
    @Id
    @Column(name = "event_id")
    UUID eventId;
    @Column(name = "actor_id")
    UUID actorId;
    @Column(name = "actor_role_snapshot")
    String actorRoleSnapshot;
    @Column(name = "counts_as_student")
    boolean countsAsStudent;
    @Column(name = "session_id")
    UUID sessionId;
    @Column(name = "question_id")
    UUID questionId;
    @Column(name = "question_version_id")
    UUID questionVersionId;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "section_id")
    UUID sectionId;
    @Column(name = "material_version_id")
    UUID materialVersionId;
    @Column(name = "occurred_at")
    Instant occurredAt;

    protected QaQuestionActivityEntity() {
    }

    static QaQuestionActivityEntity create(UUID eventId, UUID actorId, String actorRoleSnapshot,
            boolean countsAsStudent, UUID sessionId, UUID questionId, UUID questionVersionId,
            UUID courseId, UUID sectionId, UUID materialVersionId, Instant now) {
        QaQuestionActivityEntity activity = new QaQuestionActivityEntity();
        activity.eventId = eventId;
        activity.actorId = actorId;
        activity.actorRoleSnapshot = actorRoleSnapshot;
        activity.countsAsStudent = countsAsStudent;
        activity.sessionId = sessionId;
        activity.questionId = questionId;
        activity.questionVersionId = questionVersionId;
        activity.courseId = courseId;
        activity.sectionId = sectionId;
        activity.materialVersionId = materialVersionId;
        activity.occurredAt = now;
        return activity;
    }

    QaPorts.QuestionActivity view() {
        return new QaPorts.QuestionActivity(eventId, actorId, actorRoleSnapshot, countsAsStudent,
                sessionId, questionId, questionVersionId, courseId, sectionId, materialVersionId,
                occurredAt);
    }
}

@Entity
@Table(name = "qa_feedback_evidence", schema = "public")
class QaFeedbackEvidenceEntity {
    @Id
    @Column(name = "feedback_id")
    UUID feedbackId;
    @Column(name = "session_id")
    UUID sessionId;
    @Column(name = "question_version_id")
    UUID questionVersionId;
    @Column(name = "answer_version_id")
    UUID answerVersionId;
    @Column(name = "retained_at")
    Instant retainedAt;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "citation_ids")
    String citationIds;

    protected QaFeedbackEvidenceEntity() {
    }

    static QaFeedbackEvidenceEntity create(UUID feedbackId, UUID sessionId, UUID questionVersionId,
            UUID answerVersionId, String citationIds, Instant now) {
        QaFeedbackEvidenceEntity evidence = new QaFeedbackEvidenceEntity();
        evidence.feedbackId = feedbackId;
        evidence.sessionId = sessionId;
        evidence.questionVersionId = questionVersionId;
        evidence.answerVersionId = answerVersionId;
        evidence.citationIds = citationIds;
        evidence.retainedAt = now;
        return evidence;
    }
}
