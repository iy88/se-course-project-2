package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Re-dispatches unfinished extraction tasks from durable business state. It never reads storage or
 * extracts content; the worker role consumes the resulting task.
 */
@Service
public class MaterialExtractionRecovery {
    private final MaterialExtractionRepository extractions;
    private final MaterialFileRepository files;
    private final MaterialVersionRepository versions;
    private final MaterialExtractions service;
    private final MaterialTasks tasks;
    private final Duration claimTimeout;
    private final Duration redispatchDelay;

    public MaterialExtractionRecovery(MaterialExtractionRepository extractions, MaterialFileRepository files,
            MaterialVersionRepository versions, MaterialExtractions service, MaterialTasks tasks,
            @Value("${MATERIAL_EXTRACTION_CLAIM_TIMEOUT_MS:120000}") long claimTimeoutMs,
            @Value("${MATERIAL_REDISPATCH_DELAY_MS:30000}") long redispatchDelayMs) {
        if (claimTimeoutMs < 1 || redispatchDelayMs < 1) {
            throw new IllegalArgumentException("Material recovery delays must be positive.");
        }
        this.extractions = extractions;
        this.files = files;
        this.versions = versions;
        this.service = service;
        this.tasks = tasks;
        this.claimTimeout = Duration.ofMillis(claimTimeoutMs);
        this.redispatchDelay = Duration.ofMillis(redispatchDelayMs);
    }

    @Transactional(readOnly = true)
    public List<UUID> candidates(Instant now, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Recovery batch size must be positive.");
        }
        LinkedHashSet<UUID> versionIds = new LinkedHashSet<>();
        for (MaterialExtractionEntity extraction : extractions.recoverable(now, now.minus(claimTimeout), limit)) {
            versionIds.add(extraction.materialVersionId());
        }
        versionIds.addAll(files.extractionMissing(limit));
        return versionIds.stream().limit(limit).toList();
    }

    @Transactional
    public boolean recover(UUID versionId, Instant now) {
        MaterialExtractionEntity latest = extractions.latest(versionId).orElse(null);
        if (latest != null) {
            latest = extractions.attemptLocked(versionId, latest.attempt()).orElse(null);
            if (latest == null) {
                return false;
            }
        }
        MaterialVersionEntity version = versions.find(versionId, false).orElse(null);
        if (version == null || !MaterialExtractions.eligibleVersion(version)) {
            return false;
        }
        MaterialFileEntity file = files.active(versionId, true).orElse(null);
        if (file == null || file.uploadState() != MaterialUploadState.CONFIRMED || file.objectId() == null) {
            return false;
        }
        String fingerprint = MaterialExtractions.fingerprint(file);
        if (!MaterialExtractions.acceptsFingerprint(version, fingerprint)) {
            return false;
        }
        return reconcile(version, file, fingerprint, latest, now);
    }

    private boolean reconcile(MaterialVersionEntity version, MaterialFileEntity file, String fingerprint,
            MaterialExtractionEntity latest, Instant now) {
        UUID versionId = version.id();
        if (latest == null) {
            if (extractions.latest(versionId).isPresent()) {
                return false;
            }
            service.schedule(version, file, fingerprint, now);
            return true;
        }
        MaterialExtractionEntity current = extractions.latest(versionId).orElse(null);
        if (current == null || !current.id().equals(latest.id())) {
            return false;
        }
        if (!latest.sourceFileSetFingerprint().equals(fingerprint)) {
            if (latest.status() == MaterialExtractionState.RUNNING && expired(latest, now)) {
                latest.failed("The extraction claim expired.", now);
            }
            service.schedule(version, file, fingerprint, now);
            return true;
        }
        return switch (latest.status()) {
            case READY, FAILED -> false;
            case RUNNING -> expired(latest, now)
                    && service.recoverExpiredClaim(versionId, latest.attempt(), now, claimTimeout);
            case WAITING -> {
                if (latest.nextAttemptAt() != null && latest.nextAttemptAt().isAfter(now)) {
                    yield false;
                }
                yield ensureDispatch(latest, now);
            }
        };
    }

    private boolean ensureDispatch(MaterialExtractionEntity extraction, Instant now) {
        UUID versionId = extraction.materialVersionId();
        String payloadRef = versionId + ":" + extraction.attempt();
        var latest = tasks.latestDispatch(MaterialTasks.EXTRACT_ROUTE, versionId);
        if (latest.isEmpty()) {
            tasks.extraction(versionId, extraction.attempt(), extraction.attempt() + 1, now);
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
        tasks.extraction(versionId, extraction.attempt(), dispatch.dispatchNo() + 1, now);
        return true;
    }

    private boolean expired(MaterialExtractionEntity extraction, Instant now) {
        return extraction.startedAt() == null || !extraction.startedAt().isAfter(now.minus(claimTimeout));
    }
}
