package io.github.iy88.project2.material;

import io.github.iy88.project2.material.review.MaterialReviews;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Recovery sweep for approved candidates whose verification committed while a receipt callback or
 * the process was unavailable. Each candidate runs in its own transaction and locks the latest
 * receipt under the same transaction that activates the material.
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
                reviews.recoverVerifiedReceipt(versionId, now);
            } catch (RuntimeException failure) {
                LOG.warn("Material index receipt recovery failed ({})", failure.getClass().getSimpleName());
            }
        }
    }
}
