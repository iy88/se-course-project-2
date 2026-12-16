package io.github.iy88.project2.material.extraction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "material_extraction_block", schema = "public")
public class MaterialExtractionBlockEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "extraction_id")
    private UUID extractionId;

    private int ordinal;

    @Column(name = "unit_type")
    private String unitType;

    @Column(name = "unit_ref")
    private String unitRef;

    @Column(name = "file_id")
    private UUID fileId;

    @Column(name = "object_id")
    private UUID objectId;

    private String text;

    protected MaterialExtractionBlockEntity() { }

    public MaterialExtractionBlockEntity(UUID extractionId, int ordinal, String unitType, String unitRef,
            UUID fileId, UUID objectId, String text) {
        this.extractionId = extractionId;
        this.ordinal = ordinal;
        this.unitType = unitType;
        this.unitRef = unitRef;
        this.fileId = fileId;
        this.objectId = objectId;
        this.text = text;
    }

    public Long id() {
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

    public UUID fileId() {
        return fileId;
    }

    public UUID objectId() {
        return objectId;
    }

    public String text() {
        return text;
    }
}
