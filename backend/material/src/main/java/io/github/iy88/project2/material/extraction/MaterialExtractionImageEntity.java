package io.github.iy88.project2.material.extraction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "material_extraction_image", schema = "public")
public class MaterialExtractionImageEntity {
    @Id
    private UUID id;

    @Column(name = "extraction_id")
    private UUID extractionId;

    private int attempt;

    @Column(name = "file_id")
    private UUID fileId;

    @Column(name = "source_object_id")
    private UUID sourceObjectId;

    @Column(name = "derived_object_id")
    private UUID derivedObjectId;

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

    protected MaterialExtractionImageEntity() { }

    public MaterialExtractionImageEntity(UUID id, UUID extractionId, int attempt, UUID fileId,
            UUID sourceObjectId, UUID derivedObjectId, String unitType, String unitRef, int imageOrdinal,
            String kind, String mediaType, String checksum) {
        this.id = id;
        this.extractionId = extractionId;
        this.attempt = attempt;
        this.fileId = fileId;
        this.sourceObjectId = sourceObjectId;
        this.derivedObjectId = derivedObjectId;
        this.unitType = unitType;
        this.unitRef = unitRef;
        this.imageOrdinal = imageOrdinal;
        this.kind = kind;
        this.mediaType = mediaType;
        this.checksum = checksum;
    }

    public UUID id() {
        return id;
    }

    public UUID extractionId() {
        return extractionId;
    }

    public int attempt() {
        return attempt;
    }

    public UUID fileId() {
        return fileId;
    }

    public UUID sourceObjectId() {
        return sourceObjectId;
    }

    public UUID derivedObjectId() {
        return derivedObjectId;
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
}
