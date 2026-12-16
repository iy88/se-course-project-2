package io.github.iy88.project2.material.review;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "material_feedback_revision", schema = "public")
public class MaterialFeedbackRevisionEntity {
    @Id
    @Column(name = "candidate_version_id")
    private UUID candidateVersionId;

    @Column(name = "feedback_id")
    private UUID feedbackId;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "submission_order")
    private int submissionOrder;

    protected MaterialFeedbackRevisionEntity() { }

    public MaterialFeedbackRevisionEntity(UUID candidateVersionId, UUID feedbackId, UUID materialId,
            int submissionOrder) {
        this.candidateVersionId = candidateVersionId;
        this.feedbackId = feedbackId;
        this.materialId = materialId;
        this.submissionOrder = submissionOrder;
    }

    public UUID candidateVersionId() {
        return candidateVersionId;
    }

    public UUID feedbackId() {
        return feedbackId;
    }

    public UUID materialId() {
        return materialId;
    }

    public int submissionOrder() {
        return submissionOrder;
    }
}
