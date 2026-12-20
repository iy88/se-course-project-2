package io.github.iy88.project2.qa.stream;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "qa_answer_basis", schema = "public")
@IdClass(AnswerBasisEntity.Key.class)
class AnswerBasisEntity {
    @Id
    @Column(name = "answer_version_id")
    private UUID answerVersionId;

    @Id
    @Column(name = "material_version_id")
    private UUID materialVersionId;

    @Column(name = "material_id")
    private UUID materialId;

    protected AnswerBasisEntity() {
    }

    AnswerBasisEntity(UUID answerVersionId, UUID materialVersionId, UUID materialId) {
        this.answerVersionId = answerVersionId;
        this.materialVersionId = materialVersionId;
        this.materialId = materialId;
    }

    UUID answerVersionId() {
        return answerVersionId;
    }

    UUID materialVersionId() {
        return materialVersionId;
    }

    UUID materialId() {
        return materialId;
    }

    static class Key implements Serializable {
        private UUID answerVersionId;
        private UUID materialVersionId;

        protected Key() {
        }

        Key(UUID answerVersionId, UUID materialVersionId) {
            this.answerVersionId = answerVersionId;
            this.materialVersionId = materialVersionId;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key key)) {
                return false;
            }
            return Objects.equals(answerVersionId, key.answerVersionId)
                    && Objects.equals(materialVersionId, key.materialVersionId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(answerVersionId, materialVersionId);
        }
    }
}
