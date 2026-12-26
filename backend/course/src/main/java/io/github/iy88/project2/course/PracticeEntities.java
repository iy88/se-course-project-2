package io.github.iy88.project2.course;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "course_practice", schema = "public")
class PracticeEntity {
    @Id
    UUID id;
    @Column(name = "content_id")
    UUID contentId;
    @Column(name = "section_id")
    UUID sectionId;
    @JdbcTypeCode(SqlTypes.JSON)
    String questions;

    PracticeEntity copy(UUID target) {
        var result = new PracticeEntity();
        result.id = UUID.randomUUID();
        result.contentId = target;
        result.sectionId = sectionId;
        result.questions = questions;
        return result;
    }
}

@Entity
@Table(name = "practice_attempt", schema = "public")
class PracticeAttemptEntity {
    @Id
    UUID id;
    @Column(name = "account_id")
    UUID accountId;
    @Column(name = "version_id")
    UUID versionId;
    @JdbcTypeCode(SqlTypes.JSON)
    String selections;
    @Column(name = "correct_count")
    int correctCount;
    @Column(name = "submitted_at")
    Instant submittedAt;
}

@Entity
@Table(name = "practice_favorite", schema = "public")
class PracticeFavoriteEntity {
    @Id
    UUID id;
    @Column(name = "account_id")
    UUID accountId;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "section_id")
    UUID sectionId;
    @Column(name = "saved_at")
    Instant savedAt;
}

@Entity
@Table(name = "course_favorite", schema = "public")
class CourseFavoriteEntity {
    @Id
    UUID id;
    @Column(name = "account_id")
    UUID accountId;
    @Column(name = "course_id")
    UUID courseId;
    @Column(name = "saved_at")
    Instant savedAt;
}
