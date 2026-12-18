package io.github.iy88.project2.material;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.review.MaterialReviews;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Applies persisted search receipts for approved candidates. The provider's post-commit wake
 * drives the normal path immediately; the periodic sweep is only the fallback for missed wakes,
 * restarts, or unavailable listeners. Each candidate runs in its own material transaction and
 * locks the latest receipt under the same transaction that updates the version.
 */
@Component
public class MaterialPublicationRecovery {
    private static final Logger LOG = LoggerFactory.getLogger(MaterialPublicationRecovery.class);
    private final MaterialReviews reviews;
    private final Clock clock;

    public MaterialPublicationRecovery(MaterialReviews reviews, Clock clock) {
        this.reviews = reviews;
        this.clock = clock;
    }

    /** Applies the latest durable receipt without waiting for the scheduled recovery sweep. */
    @EventListener
    public void receiptAvailable(PublicationPort.ReceiptAvailable event) {
        if (event == null || event.candidate() == null
                || event.candidate().kind() != PublicationPort.Kind.MATERIAL) {
            return;
        }
        PublicationPort.Candidate candidate = event.candidate();
        try {
            reviews.applyLatestReceipt(candidate, clock.instant());
        } catch (RuntimeException failure) {
            LOG.warn("Material index receipt wake failed ({})", failure.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${MATERIAL_INDEX_RECEIPT_RECOVERY_INTERVAL_MS:1000}")
    public void recover() {
        Instant now = clock.instant();
        List<UUID> pending;
        try {
            pending = reviews.pendingApprovedVersionIds();
        } catch (RuntimeException failure) {
            LOG.warn("Material index receipt sweep could not read pending candidates ({})",
                    failure.getClass().getSimpleName());
            return;
        }
        for (UUID versionId : pending) {
            try {
                reviews.queueIndexIfReady(versionId, now);
                reviews.recoverVerifiedReceipt(versionId, now);
            } catch (RuntimeException failure) {
                LOG.warn("Material index receipt recovery failed ({})", failure.getClass().getSimpleName());
            }
        }
    }
}
