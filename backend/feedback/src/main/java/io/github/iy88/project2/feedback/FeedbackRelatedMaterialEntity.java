package io.github.iy88.project2.feedback;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One material inside the evidence scope fixed when the feedback was submitted. */
@Entity
@Table(name = "feedback_related_material", schema = "public")
class FeedbackRelatedMaterialEntity {
    @Id
    @Column(name = "related_material_id")
    private UUID relatedMaterialId;

    @Column(name = "feedback_id")
    private UUID feedbackId;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "material_version_id")
    private UUID materialVersionId;

    protected FeedbackRelatedMaterialEntity() {
    }

    static FeedbackRelatedMaterialEntity of(UUID feedbackId, UUID materialId, UUID materialVersionId) {
        FeedbackRelatedMaterialEntity entity = new FeedbackRelatedMaterialEntity();
        entity.relatedMaterialId = UUID.randomUUID();
        entity.feedbackId = feedbackId;
        entity.materialId = materialId;
        entity.materialVersionId = materialVersionId;
        return entity;
    }

    UUID materialId() {
        return materialId;
    }

    UUID materialVersionId() {
        return materialVersionId;
    }

    FeedbackViews.FeedbackRelatedMaterial view() {
        return new FeedbackViews.FeedbackRelatedMaterial(materialId, materialVersionId);
    }
}
