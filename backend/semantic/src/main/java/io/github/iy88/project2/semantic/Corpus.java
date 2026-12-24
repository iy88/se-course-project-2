package io.github.iy88.project2.semantic;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "semantic_corpus")
class Corpus {
    @Id
    String modelGeneration;
    long corpusRevision;
    UUID networkProjectionId;
    Long networkRevision;
    Double minimumSimilarity;
    @jakarta.persistence.Column(name = "local_k")
    Integer localK;
    Instant computedAt;

    protected Corpus() { }

    void publish(UUID projection, long revision, double threshold) {
        if (revision > corpusRevision || networkRevision != null && revision < networkRevision) {
            throw new IllegalStateException("Cannot publish this network revision");
        }
        networkRevision = revision;
        networkProjectionId = projection;
        minimumSimilarity = threshold;
        computedAt = Instant.now();
    }
}
