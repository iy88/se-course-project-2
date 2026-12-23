package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "qa_attachment_image", schema = "public")
public class QaAttachmentImageEntity {
    @Id
    private UUID id;

    @Column(name = "extraction_id")
    private UUID extractionId;

    private int ordinal;

    @Column(name = "unit_type")
    private String unitType;

    @Column(name = "unit_ref")
    private String unitRef;

    @Column(name = "image_ordinal")
    private int imageOrdinal;

    private String kind;

    @Column(name = "media_type")
    private String mediaType;

    private String checksum;

    @Column(name = "object_id")
    private UUID objectId;

    protected QaAttachmentImageEntity() { }

    public QaAttachmentImageEntity(UUID id, UUID extractionId, int ordinal, String unitType, String unitRef,
            int imageOrdinal, String kind, String mediaType, String checksum, UUID objectId) {
        this.id = id;
        this.extractionId = extractionId;
        this.ordinal = ordinal;
        this.unitType = unitType;
        this.unitRef = unitRef;
        this.imageOrdinal = imageOrdinal;
        this.kind = kind;
        this.mediaType = mediaType;
        this.checksum = checksum;
        this.objectId = objectId;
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

    public int imageOrdinal() {
        return imageOrdinal;
    }

    public String kind() {
        return kind;
    }

    public String mediaType() {
        return mediaType;
    }

    public String checksum() {
        return checksum;
    }

    public UUID objectId() {
        return objectId;
    }
}
