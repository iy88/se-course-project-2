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
    @jakarta.persistence.Column(name = "course_k")
    Integer courseK;
    @jakarta.persistence.Column(name = "cross_k")
    Integer crossK;
    @jakarta.persistence.Column(name = "network_algorithm")
    String networkAlgorithm;
    Instant computedAt;

    protected Corpus() { }

    boolean canReuseNetwork(long revision, SemanticSettings settings, String algorithm) {
        return networkProjectionId != null && networkRevision != null && networkRevision <= revision
                && algorithm.equals(networkAlgorithm) && Double.valueOf(settings.threshold).equals(minimumSimilarity)
                && Integer.valueOf(settings.localK).equals(localK) && Integer.valueOf(settings.courseK).equals(courseK)
                && Integer.valueOf(settings.crossK).equals(crossK);
    }

    void publish(UUID projection, long revision, SemanticSettings settings, String algorithm) {
        if (revision > corpusRevision || networkRevision != null && revision < networkRevision) {
            throw new IllegalStateException("Cannot publish this network revision");
        }
        networkRevision = revision;
        networkProjectionId = projection;
        minimumSimilarity = settings.threshold;
        localK = settings.localK;
        courseK = settings.courseK;
        crossK = settings.crossK;
        networkAlgorithm = algorithm;
        computedAt = Instant.now();
    }
}
