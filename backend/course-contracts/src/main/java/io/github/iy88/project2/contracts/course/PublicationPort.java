package io.github.iy88.project2.contracts.course;

import java.util.Optional;
import java.util.UUID;

public interface PublicationPort {
    enum Kind { COURSE, MATERIAL }

    enum Outcome { VERIFIED, RETRYABLE_FAILURE, RETRIES_EXHAUSTED, SUPERSEDED }

    record Candidate(Kind kind, UUID subjectId, UUID candidateId, long publicationEpoch, String inputDigest) { }

    record Intent(Candidate candidate, UUID expectedPublishedContentId, Long sourceRevision,
            String fileSetFingerprint) { }

    record ExecutionKey(Candidate candidate, long attempt) { }

    record Verification(String modelGeneration, int vectorDimensions, String indexScope, int expectedDocumentCount,
            int actualDocumentCount, String verificationDigest) { }

    record Receipt(ExecutionKey execution, Outcome outcome, Verification verification, String failureCode) { }

    record RetiredScope(Candidate candidate, String scope) { }

    // Register alongside the caller's business write; no remote call occurs here.
    void register(Intent intent);

    ExecutionKey requestRetry(Candidate candidate, String idempotencyKey);

    // Protect the checked execution from a competing attempt advance until the business transaction ends.
    Optional<Receipt> lockCurrentReceipt(ExecutionKey expected);

    // Lock the candidate's current latest execution and return its receipt. Retired candidates and
    // candidates whose input digest no longer matches have no current receipt.
    Optional<Receipt> lockLatestReceipt(Candidate candidate);

    // Advance the searchable index revision inside the caller's business transaction. Business
    // visibility can change after verification, so callers use this as the final invalidation.
    void visibilityChanged();

    void retire(RetiredScope retiredScope);
}
