package io.github.iy88.project2.contracts.course;

import java.util.Objects;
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

    /**
     * Advisory post-commit wake published inside the same application after a durable receipt is
     * recorded for the stable candidate. Listeners must open their own transaction and replay
     * {@link #lockLatestReceipt(Candidate)} before applying any change.
     */
    record ReceiptAvailable(Candidate candidate) {
        public ReceiptAvailable {
            Objects.requireNonNull(candidate, "candidate");
        }
    }

    // Register alongside the caller's business write; no remote call occurs here.
    void register(Intent intent);

    ExecutionKey requestRetry(Candidate candidate, String idempotencyKey);

    // Protect the checked execution from a competing attempt advance until the business transaction ends.
    Optional<Receipt> lockCurrentReceipt(ExecutionKey expected);

    // Lock the candidate's current latest execution and return its receipt. A candidate whose input
    // digest no longer matches has no current receipt. A retired candidate can replay only its latest
    // SUPERSEDED receipt; an expired verification remains inaccessible.
    Optional<Receipt> lockLatestReceipt(Candidate candidate);

    // Read-only observation for coordination; callers must replay the locked receipt before changing state.
    default Optional<Receipt> latestReceipt(Candidate candidate) {
        return lockLatestReceipt(candidate);
    }

    // Advance the searchable index revision inside the caller's business transaction. Business
    // visibility can change after verification, so callers use this as the final invalidation.
    void visibilityChanged();

    void retire(RetiredScope retiredScope);
}
