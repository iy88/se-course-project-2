package io.github.iy88.project2.qa.stream;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.UUID;

@Entity
@Table(name = "qa_citation", schema = "public")
class CitationEntity {
    @Id
    @Column(name = "citation_id")
    private UUID citationId;

    @Column(name = "answer_version_id")
    private UUID answerVersionId;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "material_version_id")
    private UUID materialVersionId;

    @Column(name = "material_file_id")
    private UUID materialFileId;

    @Column(name = "title_snapshot")
    private String titleSnapshot;

    @Column(name = "file_name_snapshot")
    private String fileNameSnapshot;

    @Column(name = "course_title_snapshot")
    private String courseTitleSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "locator_snapshot")
    private String locatorSnapshot;

    @Column(name = "ordinal")
    private Integer ordinal;

    protected CitationEntity() {
    }

    CitationEntity(UUID citationId, UUID answerVersionId, UUID materialId, UUID materialVersionId,
            UUID materialFileId, String titleSnapshot, String fileNameSnapshot,
            String courseTitleSnapshot, String locatorSnapshot, Integer ordinal) {
        this.citationId = citationId;
        this.answerVersionId = answerVersionId;
        this.materialId = materialId;
        this.materialVersionId = materialVersionId;
        this.materialFileId = materialFileId;
        this.titleSnapshot = titleSnapshot;
        this.fileNameSnapshot = fileNameSnapshot;
        this.courseTitleSnapshot = courseTitleSnapshot;
        this.locatorSnapshot = locatorSnapshot;
        this.ordinal = ordinal;
    }

    UUID citationId() {
        return citationId;
    }

    UUID answerVersionId() {
        return answerVersionId;
    }

    UUID materialId() {
        return materialId;
    }

    UUID materialVersionId() {
        return materialVersionId;
    }

    UUID materialFileId() {
        return materialFileId;
    }

    String titleSnapshot() {
        return titleSnapshot;
    }

    String fileNameSnapshot() {
        return fileNameSnapshot;
    }

    String courseTitleSnapshot() {
        return courseTitleSnapshot;
    }

    String locatorSnapshot() {
        return locatorSnapshot;
    }

    Integer ordinal() {
        return ordinal;
    }
}
