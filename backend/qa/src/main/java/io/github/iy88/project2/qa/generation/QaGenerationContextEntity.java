package io.github.iy88.project2.qa.generation;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/** Immutable message reference snapshot accepted with one generation. */
@Entity
@Table(name = "qa_generation_context", schema = "public")
public class QaGenerationContextEntity {
    @EmbeddedId
    private GenerationContextKey id;

    @Column(name = "session_id", nullable = false)
    private UUID sessionId;

    @Column(name = "question_version_id")
    private UUID questionVersionId;

    @Column(name = "answer_version_id")
    private UUID answerVersionId;

    protected QaGenerationContextEntity() {
    }

    public QaGenerationContextEntity(UUID generationId, UUID sessionId, int ordinal, UUID questionVersionId,
            UUID answerVersionId) {
        if ((questionVersionId == null) == (answerVersionId == null)) {
            throw new IllegalArgumentException("exactly one context version reference is required");
        }
        this.id = new GenerationContextKey(generationId, ordinal);
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.questionVersionId = questionVersionId;
        this.answerVersionId = answerVersionId;
    }

    public GenerationContextKey id() { return id; }
    public UUID generationId() { return id.generationId(); }
    public int ordinal() { return id.ordinal(); }
    public UUID sessionId() { return sessionId; }
    public UUID questionVersionId() { return questionVersionId; }
    public UUID answerVersionId() { return answerVersionId; }
}
