package io.github.iy88.project2.qa.attachment;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scheduler role dispatcher for unreferenced staged QA derived objects; OSS work stays on Workers. */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
public class QaAttachmentOrphanCleanupScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(QaAttachmentOrphanCleanupScheduler.class);
    private final QaAttachmentOrphanCleanup recovery;
    private final Clock clock;
    private final int batchSize;

    public QaAttachmentOrphanCleanupScheduler(QaAttachmentOrphanCleanup recovery, Clock clock,
            @Value("${QA_ATTACHMENT_CLEANUP_SCAN_BATCH_SIZE:16}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("QA_ATTACHMENT_CLEANUP_SCAN_BATCH_SIZE must be positive.");
        }
        this.recovery = recovery;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${QA_ATTACHMENT_CLEANUP_SCAN_INTERVAL_MS:5000}")
    public void recover() {
        Instant now = clock.instant();
        List<UUID> candidates;
        try {
            candidates = recovery.candidates(now, batchSize);
        } catch (RuntimeException failure) {
            LOG.warn("QA orphan cleanup candidates could not be read ({})",
                    failure.getClass().getSimpleName());
            return;
        }
        for (UUID objectId : candidates) {
            try {
                recovery.dispatch(objectId, now);
            } catch (RuntimeException failure) {
                LOG.warn("QA orphan cleanup dispatch failed ({})", failure.getClass().getSimpleName());
            }
        }
    }
}
