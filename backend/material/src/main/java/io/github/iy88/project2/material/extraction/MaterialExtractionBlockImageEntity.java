package io.github.iy88.project2.material.extraction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "material_extraction_block_image", schema = "public")
public class MaterialExtractionBlockImageEntity {
    @Id
    private UUID id;

    @Column(name = "extraction_id")
    private UUID extractionId;

    @Column(name = "block_id")
    private Long blockId;

    @Column(name = "image_id")
    private UUID imageId;

    @Column(name = "file_id")
    private UUID fileId;

    private int attempt;

    @Column(name = "relation_type")
    private String relationType;

    private int ordinal;

    protected MaterialExtractionBlockImageEntity() { }

    public MaterialExtractionBlockImageEntity(UUID id, UUID extractionId, Long blockId, UUID imageId,
            UUID fileId, int attempt, String relationType, int ordinal) {
        this.id = id;
        this.extractionId = extractionId;
        this.blockId = blockId;
        this.imageId = imageId;
        this.fileId = fileId;
        this.attempt = attempt;
        this.relationType = relationType;
        this.ordinal = ordinal;
    }

    public UUID id() {
        return id;
    }

    public UUID extractionId() {
        return extractionId;
    }

    public Long blockId() {
        return blockId;
    }

    public UUID imageId() {
        return imageId;
    }

    public UUID fileId() {
        return fileId;
    }

    public int attempt() {
        return attempt;
    }

    public String relationType() {
        return relationType;
    }

    public int ordinal() {
        return ordinal;
    }
}
