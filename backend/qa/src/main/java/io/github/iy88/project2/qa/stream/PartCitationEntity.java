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
@Table(name = "qa_part_citation", schema = "public")
@IdClass(PartCitationEntity.Key.class)
class PartCitationEntity {
    @Id
    @Column(name = "part_id")
    private UUID partId;

    @Id
    @Column(name = "citation_id")
    private UUID citationId;

    @Column(name = "ordinal")
    private Integer ordinal;

    protected PartCitationEntity() {
    }

    PartCitationEntity(UUID partId, UUID citationId, Integer ordinal) {
        this.partId = partId;
        this.citationId = citationId;
        this.ordinal = ordinal;
    }

    UUID partId() {
        return partId;
    }

    UUID citationId() {
        return citationId;
    }

    Integer ordinal() {
        return ordinal;
    }

    static class Key implements Serializable {
        private UUID partId;
        private UUID citationId;

        protected Key() {
        }

        Key(UUID partId, UUID citationId) {
            this.partId = partId;
            this.citationId = citationId;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Key key)) {
                return false;
            }
            return Objects.equals(partId, key.partId) && Objects.equals(citationId, key.citationId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(partId, citationId);
        }
    }
}
