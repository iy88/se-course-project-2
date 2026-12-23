package io.github.iy88.project2.material.upload;

import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Claims private object cleanup in a short transaction before removing its bytes outside a transaction.
 */
@Service
public class MaterialCleanups {
    private static final Duration UNCERTAIN_PUT_RECHECK = Duration.ofMinutes(5);

    private final MaterialObjectRepository objects;
    private final MaterialExtractionRepository extractions;
    private final MaterialObjectStorage storage;
    private final Duration claimTimeout;

    public MaterialCleanups(MaterialObjectRepository objects, MaterialExtractionRepository extractions,
            MaterialObjectStorage storage) {
        this(objects, extractions, storage, 120_000);
    }

    @Autowired
    public MaterialCleanups(MaterialObjectRepository objects, MaterialExtractionRepository extractions,
            MaterialObjectStorage storage, @Value("${MATERIAL_EXTRACTION_CLAIM_TIMEOUT_MS:120000}") long claimTimeoutMs) {
        this.objects = objects;
        this.extractions = extractions;
        this.storage = storage;
        this.claimTimeout = Duration.ofMillis(claimTimeoutMs);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Deletion> claim(UUID objectId, String objectKey, Instant now) {
        MaterialObjectEntity object = objects.find(objectId, true).orElse(null);
        if (object == null || !object.objectKey().equals(objectKey) || !object.cleanupDue(now)) {
            return Optional.empty();
        }
        // Preserve staging while the execution has a live lease. SKIP LOCKED avoids
        // waiting for the attempt row while publication waits for the object row.
        UUID writer = object.stagedExtractionId();
        boolean waitingForWriter = writer != null && !extractions.tryLockWriter(writer, now.minus(claimTimeout));
        if (!waitingForWriter) {
            object.claimCleanup();
        }
        return Optional.of(new Deletion(objectId, objectKey, waitingForWriter, object.derivedPutPending()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void delete(Deletion deletion) throws IOException {
        if (deletion.waitingForWriter()) {
            throw new IllegalStateException("Material object cleanup is waiting for the staging writer.");
        }
        storage.delete(deletion.objectKey());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markDeleted(Deletion deletion, Instant now) {
        MaterialObjectEntity object = objects.find(deletion.objectId(), true).orElse(null);
        if (object == null || deletion.waitingForWriter() || !"CLEANUP_CLAIMED".equals(object.objectStatus())
                || object.derivedPutPending() != deletion.derivedPutPending()) {
            return false;
        }
        object.deleted();
        if (deletion.derivedPutPending()) {
            // Losing the writer lock does not cancel an in-flight request at object storage.
            object.retryDeleteAt(now.plus(UNCERTAIN_PUT_RECHECK));
        }
        return true;
    }

    public record Deletion(UUID objectId, String objectKey, boolean waitingForWriter, boolean derivedPutPending) { }
}
