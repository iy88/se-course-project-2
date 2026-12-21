package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "qa_attachment_text_segment", schema = "public")
public class QaAttachmentTextSegmentEntity {
    @Id
    private UUID id;

    @Column(name = "extraction_id")
    private UUID extractionId;

    private int ordinal;

    @Column(name = "unit_type")
    private String unitType;

    @Column(name = "unit_ref")
    private String unitRef;

    private String text;

    protected QaAttachmentTextSegmentEntity() { }

    public QaAttachmentTextSegmentEntity(UUID id, UUID extractionId, int ordinal, String unitType,
            String unitRef, String text) {
        this.id = id;
        this.extractionId = extractionId;
        this.ordinal = ordinal;
        this.unitType = unitType;
        this.unitRef = unitRef;
        this.text = text;
    }

    public UUID id() {
        return id;
    }

    public UUID extractionId() {
        return extractionId;
    }

    public int ordinal() {
        return ordinal;
    }

    public String unitType() {
        return unitType;
    }

    public String unitRef() {
        return unitRef;
    }

    public String text() {
        return text;
    }
}
