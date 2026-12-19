package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Applies receipt outcomes after the shared publication locks have refreshed managed state. */
final class CoursePublicationReceipts {
    private final CourseRepository repo;
    private final PublicationPort publications;

    CoursePublicationReceipts(CourseRepository repo, PublicationPort publications) {
        this.repo = repo;
        this.publications = publications;
    }

    String verifiedScopeFor(PublicationPort.Candidate candidate) {
        Optional<PublicationPort.Receipt> receipt = publications.lockLatestReceipt(candidate);
        if (receipt.isEmpty()
                || receipt.get().outcome() != PublicationPort.Outcome.VERIFIED
                || receipt.get().execution() == null
                || !sameCandidate(candidate, receipt.get().execution().candidate())
                || receipt.get().verification() == null
                || receipt.get().verification().indexScope() == null
                || receipt.get().verification().indexScope().isBlank()) {
            return null;
        }
        return receipt.get().verification().indexScope();
    }

    boolean recordRetryableAttempt(PublicationPort.ExecutionKey execution) {
        CoursePublicationEntity publication = repo.publication(execution.candidate().candidateId()).orElse(null);
        if (publication == null) {
            return false;
        }
        repo.course(publication.courseId, true);
        repo.refreshPublication(publication);
        if (!"PENDING".equals(publication.status)
                || publication.publicationEpoch != execution.candidate().publicationEpoch()
                || execution.attempt() < publication.attempt) {
            return false;
        }
        Instant now = Instant.now();
        publication.receiptCheckedAt = now;
        if (execution.attempt() > publication.attempt) {
            publication.attempt = execution.attempt();
            publication.updatedAt = now;
            repo.flush();
        }
        return true;
    }

    boolean applySupersededReceipt(PublicationPort.ExecutionKey execution) {
        CoursePublicationEntity publication = repo.publication(execution.candidate().candidateId()).orElse(null);
        if (publication == null) {
            return false;
        }
        repo.course(publication.courseId, true);
        repo.refreshPublication(publication);
        if (!"PENDING".equals(publication.status)
                || publication.publicationEpoch != execution.candidate().publicationEpoch()
                || execution.attempt() < publication.attempt) {
            return false;
        }
        Instant now = Instant.now();
        publication.receiptCheckedAt = now;
        if (execution.attempt() > publication.attempt) {
            publication.attempt = execution.attempt();
            publication.updatedAt = now;
        }
        markSuperseded(publication);
        return true;
    }

    boolean applyExhaustedReceipt(PublicationPort.ExecutionKey execution, String failureCode) {
        PublicationPort.Candidate candidate = execution.candidate();
        CoursePublicationEntity publication = repo.publication(candidate.candidateId()).orElse(null);
        if (publication == null) {
            return false;
        }
        CourseEntity course = repo.course(candidate.subjectId(), true).orElse(null);
        repo.refreshPublication(publication);
        if (!"PENDING".equals(publication.status)
                || publication.publicationEpoch != candidate.publicationEpoch()
                || execution.attempt() < publication.attempt) {
            return false;
        }
        Instant now = Instant.now();
        publication.receiptCheckedAt = now;
        publication.attempt = Math.max(publication.attempt, execution.attempt());
        publication.status = "FAILED";
        publication.failureCode = failureCode;
        publication.updatedAt = now;
        if (course != null && course.publicationEpoch == candidate.publicationEpoch()
                && Objects.equals(course.currentPublishedContentId, publication.expectedPublishedContentId)) {
            course.publicationStatus = "FAILED";
            course.lastPublicationError = failureCode;
            course.updatedAt = now;
        }
        repo.flush();
        return true;
    }

    void lockJointMaterialReceipts(MaterialPorts.JointActivationCheck materialCheck) {
        if (materialCheck == null || materialCheck.materials() == null) {
            return;
        }
        for (MaterialPorts.JointMaterialState state : materialCheck.materials()) {
            if ("AVAILABLE".equals(state.materialVersionStatus()) || state.indexInputDigest() == null) {
                continue;
            }
            var materialCandidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL,
                    state.materialId(), state.materialVersionId(), state.sourceRevision() + 1,
                    state.indexInputDigest());
            publications.lockLatestReceipt(materialCandidate);
        }
    }

    void markReceiptCheckedIfPending(UUID contentId, Instant now) {
        CoursePublicationEntity publication = repo.publication(contentId).orElse(null);
        if (publication == null) {
            return;
        }
        repo.course(publication.courseId, true);
        repo.refreshPublication(publication);
        if ("PENDING".equals(publication.status)) {
            publication.receiptCheckedAt = now;
        }
    }

    void markSuperseded(CoursePublicationEntity publication) {
        if ("PENDING".equals(publication.status) || "FAILED".equals(publication.status)) {
            publication.status = "SUPERSEDED";
            publication.updatedAt = Instant.now();
            repo.flush();
        }
    }

    static boolean sameCandidate(PublicationPort.Candidate left, PublicationPort.Candidate right) {
        return right != null && left.kind() == right.kind() && left.subjectId().equals(right.subjectId())
                && left.candidateId().equals(right.candidateId())
                && left.publicationEpoch() == right.publicationEpoch()
                && Objects.equals(left.inputDigest(), right.inputDigest());
    }
}
