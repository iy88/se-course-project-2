package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.PublicationPort;
import java.util.UUID;

public record IndexAttempt(PublicationPort.Kind kind, UUID subjectId, UUID candidateId, long publicationEpoch,
        long attempt, String inputDigest, UUID expectedPublishedContentId, Long sourceRevision,
        String fileSetFingerprint, String status, String modelGeneration, String indexScope,
        Integer vectorDimensions, Integer expectedDocumentCount, Integer actualDocumentCount,
        String verificationDigest, String projectionRules, String outcome, String failureCode) {

    /** True when the current projection of this attempt was built by the text rules of this build. */
    public boolean currentRules() {
        return IndexDocumentBuilder.RULES_VERSION.equals(projectionRules);
    }

    public PublicationPort.Candidate candidate() {
        return new PublicationPort.Candidate(kind, subjectId, candidateId, publicationEpoch, inputDigest);
    }

    public PublicationPort.ExecutionKey key() {
        return new PublicationPort.ExecutionKey(candidate(), attempt);
    }
}
