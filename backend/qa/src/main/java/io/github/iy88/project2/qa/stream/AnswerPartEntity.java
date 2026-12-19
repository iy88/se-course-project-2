package io.github.iy88.project2.qa.stream;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "qa_answer_part", schema = "public")
class AnswerPartEntity {
    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "answer_version_id")
    private UUID answerVersionId;

    @Column(name = "ordinal")
    private int ordinal;

    @Column(name = "kind")
    private String kind;

    @Column(name = "markdown")
    private String markdown;

    protected AnswerPartEntity() {
    }

    AnswerPartEntity(UUID id, UUID answerVersionId, int ordinal, String kind, String markdown) {
        this.id = id;
        this.answerVersionId = answerVersionId;
        this.ordinal = ordinal;
        this.kind = kind;
        this.markdown = markdown;
    }

    UUID id() {
        return id;
    }

    UUID answerVersionId() {
        return answerVersionId;
    }

    int ordinal() {
        return ordinal;
    }

    String kind() {
        return kind;
    }

    String markdown() {
        return markdown;
    }

    void append(String append) {
        this.markdown = (markdown == null ? "" : markdown) + append;
    }
}
