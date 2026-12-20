package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;

/**
 * Applies persisted search receipts in bounded per-candidate transactions without in-memory state.
 * A provider post-commit wake drives the normal path; worker recovery hints scan persisted
 * progress for missed wakes and restarts.
 */
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public class CourseReceiptRecovery {
    private static final Logger LOGGER = LoggerFactory.getLogger(CourseReceiptRecovery.class);

    private final CoursePublicationService publications;
    private final int batch;

    public CourseReceiptRecovery(CoursePublicationService publications, int batch) {
        if (batch < 1 || batch > 1000) {
            throw new IllegalArgumentException("Receipt scan batch must be between 1 and 1000");
        }
        this.publications = publications;
        this.batch = batch;
    }

    @EventListener
    public void recoveryRequested(RecoveryRequested event) {
        try {
            recoverOnce();
        } catch (RuntimeException failure) {
            LOGGER.warn("Course receipt recovery could not read pending candidates ({})",
                    failure.getClass().getSimpleName());
        }
    }

    public void recoverOnce() {
        for (PublicationPort.Candidate candidate : publications.pendingReceiptCandidates(batch)) {
            recoverCandidate(candidate);
        }
    }

    /**
     * Applies a durable provider receipt after its post-commit wake. The listener replays the locked
     * latest receipt inside the course transaction before changing any business state.
     */
    @EventListener
    public void receiptAvailable(PublicationPort.ReceiptAvailable event) {
        PublicationPort.Candidate candidate = event.candidate();
        if (candidate.kind() == PublicationPort.Kind.COURSE) {
            recoverCandidate(candidate);
        } else if (candidate.kind() == PublicationPort.Kind.MATERIAL) {
            recoverJointMaterial(candidate);
        }
    }

    private void recoverJointMaterial(PublicationPort.Candidate candidate) {
        try {
            publications.reconcileJointByMaterialVersion(candidate.candidateId());
        } catch (CourseFailure failure) {
            if (failure.status() >= 400 && failure.status() < 500) {
                try {
                    publications.settleJointConflictByMaterialVersion(candidate.candidateId(), failure.code());
                } catch (RuntimeException settleFailure) {
                    LOGGER.warn("Joint material receipt conflict settlement failed for candidate {}",
                            candidate.candidateId());
                }
            } else {
                LOGGER.warn("Joint material receipt recovery deferred for candidate {}", candidate.candidateId());
            }
        } catch (RuntimeException failure) {
            LOGGER.warn("Joint material receipt recovery failed for candidate {}", candidate.candidateId());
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
