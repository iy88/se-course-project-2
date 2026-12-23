package io.github.iy88.project2.material.upload;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.material.tasks.MaterialTasks;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Re-dispatches cleanup intents from durable object state without touching object storage. */
@Service
public class MaterialCleanupRecovery {
    private final MaterialObjectRepository objects;
    private final MaterialTasks tasks;
    private final Duration redispatchDelay;
    private final Duration claimTimeout;

    public MaterialCleanupRecovery(MaterialObjectRepository objects, MaterialTasks tasks,
            @Value("${MATERIAL_REDISPATCH_DELAY_MS:30000}") long redispatchDelayMs,
            @Value("${MATERIAL_EXTRACTION_CLAIM_TIMEOUT_MS:120000}") long claimTimeoutMs) {
        if (redispatchDelayMs < 1 || claimTimeoutMs < 1) {
            throw new IllegalArgumentException("Material recovery delays must be positive.");
        }
        this.objects = objects;
        this.tasks = tasks;
        this.redispatchDelay = Duration.ofMillis(redispatchDelayMs);
        this.claimTimeout = Duration.ofMillis(claimTimeoutMs);
    }

    @Transactional(readOnly = true)
    public List<UUID> candidates(Instant now, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Recovery batch size must be positive.");
        }
        return objects.cleanupPending(now, now.minus(claimTimeout), limit)
                .stream().map(MaterialObjectEntity::id).toList();
    }

    @Transactional
    public boolean recover(UUID objectId, Instant now) {
        MaterialObjectEntity object = objects.find(objectId, true).orElse(null);
        if (object == null || !object.cleanupDue(now)
                || object.objectKey() == null || object.objectKey().isBlank()) {
            return false;
        }
        String payloadRef = object.id() + ":" + object.objectKey();
        var latest = tasks.latestDispatch(MaterialTasks.CLEANUP_ROUTE, object.id());
        if (latest.isEmpty()) {
            tasks.cleanup(object.id(), object.objectKey(), now);
            return true;
        }
        OutboxStore.Dispatch dispatch = latest.get();
        if (payloadRef.equals(dispatch.payloadRef())) {
            if ("PENDING".equals(dispatch.publishState())) {
                return false;
            }
            if ("CONFIRMED".equals(dispatch.publishState()) && dispatch.confirmedAt() != null
                    && dispatch.confirmedAt().isAfter(now.minus(redispatchDelay))) {
                return false;
            }
        }
        tasks.cleanup(object.id(), object.objectKey(), dispatch.dispatchNo() + 1, now);
        return true;
    }
}
