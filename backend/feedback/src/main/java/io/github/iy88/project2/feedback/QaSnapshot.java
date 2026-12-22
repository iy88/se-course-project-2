package io.github.iy88.project2.feedback;

import java.util.List;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
class QaSnapshot {
    protected QaSnapshot() { }

    @Column(name = "qa_question_version_id")
    private UUID questionVersionId;

    @Column(name = "qa_answer_version_id")
    private UUID answerVersionId;

    @Column(name = "qa_citation_ids")
    private UUID[] citationIds;

    @Column(name = "qa_material_ids")
    private UUID[] materialIds;

    QaSnapshot(QaFeedbackEvidence.EvidenceBinding binding) {
        questionVersionId = binding.questionVersionId();
        answerVersionId = binding.answerVersionId();
        citationIds = binding.citationIds().toArray(UUID[]::new);
        materialIds = binding.relatedMaterialIds().toArray(UUID[]::new);
    }

    UUID questionVersionId() {
        return questionVersionId;
    }

    UUID answerVersionId() {
        return answerVersionId;
    }

    List<UUID> citationIds() {
        return citationIds == null ? List.of() : List.of(citationIds);
    }

    List<UUID> materialIds() {
        return materialIds == null ? List.of() : List.of(materialIds);
    }

}
