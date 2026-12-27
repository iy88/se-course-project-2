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
@Table(name = "practice_mistake", schema = "public")
class MistakeEntity {
    @Id
    UUID id;
    @Column(name = "account_id")
    UUID accountId;
    @Column(name = "attempt_id")
    UUID attemptId;
    @Column(name = "version_id")
    UUID versionId;
    @Column(name = "question_index")
    int questionIndex;
    @JdbcTypeCode(SqlTypes.JSON)
    String snapshot;
    int selection;
    @Column(name = "added_at")
    Instant addedAt;
}
