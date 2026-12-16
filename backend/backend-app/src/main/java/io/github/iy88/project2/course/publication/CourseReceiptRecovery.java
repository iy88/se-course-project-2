package io.github.iy88.project2.course.publication;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CoursePublicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Applies persisted search receipts in bounded per-candidate transactions without in-memory state. */
public class CourseReceiptRecovery {
    private static final Logger LOGGER = LoggerFactory.getLogger(CourseReceiptRecovery.class);

    private final CoursePublicationService publications;
    private final CoursePublicationRuntimeSettings settings;

    public CourseReceiptRecovery(CoursePublicationService publications,
            CoursePublicationRuntimeSettings settings) {
        this.publications = publications;
        this.settings = settings;
    }

    @Scheduled(fixedDelayString = "#{@coursePublicationRuntimeSettings.receiptScanIntervalMs()}",
            scheduler = "coursePublicationScheduler")
    public void recoverDue() {
        recoverOnce();
    }

    public void recoverOnce() {
        for (PublicationPort.Candidate candidate : publications.pendingReceiptCandidates(settings.receiptBatch())) {
            recoverCandidate(candidate);
        }
    }

    private void recoverCandidate(PublicationPort.Candidate candidate) {
        try {
            publications.applyLatestReceipt(candidate);
        } catch (CourseFailure failure) {
            if (failure.status() >= 400 && failure.status() < 500) {
                settleConflict(candidate, failure.code());
            } else {
                LOGGER.warn("Course receipt recovery deferred for candidate {}", candidate.candidateId());
            }
        } catch (RuntimeException failure) {
            LOGGER.warn("Course receipt recovery failed for candidate {}", candidate.candidateId());
        }
    }

    private void settleConflict(PublicationPort.Candidate candidate, String failureCode) {
        try {
            publications.settleActivationConflict(candidate, failureCode);
        } catch (RuntimeException failure) {
            LOGGER.warn("Course receipt conflict settlement failed for candidate {}", candidate.candidateId());
        }
    }
}
