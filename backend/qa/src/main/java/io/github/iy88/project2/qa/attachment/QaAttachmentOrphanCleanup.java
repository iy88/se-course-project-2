package io.github.iy88.project2.qa.attachment;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Scheduler-side durable dispatch for staged derived objects that never reached publish. */
@Service
public class QaAttachmentOrphanCleanup {
    private static final Duration RECOVERY_DELAY = Duration.ofMinutes(30);
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentTasks tasks;

    public QaAttachmentOrphanCleanup(QaAttachmentObjectRepository objects, QaAttachmentTasks tasks) {
        this.objects = objects;
        this.tasks = tasks;
    }

    @Transactional(readOnly = true)
    public List<UUID> candidates(Instant now, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Orphan cleanup batch size must be positive.");
        }
        return objects.findStaleUnreferencedCleanupIds(now.minus(RECOVERY_DELAY), now,
                now.minus(QaAttachmentExtractionService.CLAIM_TIMEOUT), PageRequest.of(0, limit));
    }

    @Transactional
    public void dispatch(UUID objectId, Instant now) {
        tasks.cleanupObject(objectId, now);
    }
}
