package io.github.iy88.project2.material.upload;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Asynchronous cleanup of private material objects. Business transactions only move an object to
 * CLEANUP_PENDING and register the intent; this service removes the stored bytes and is idempotent.
 */
@Service
public class MaterialCleanups {
    private final MaterialObjectRepository objects;
    private final MaterialObjectStorage storage;

    public MaterialCleanups(MaterialObjectRepository objects, MaterialObjectStorage storage) {
        this.objects = objects;
        this.storage = storage;
    }

    @Transactional(readOnly = true)
    public List<MaterialObjectEntity> pending(int limit) {
        return objects.cleanupPending(limit);
    }

    @Transactional(readOnly = true)
    public java.util.Optional<MaterialObjectEntity> find(UUID objectId) {
        return objects.find(objectId, false);
    }

    public void delete(MaterialObjectEntity object) throws IOException {
        storage.delete(object.objectKey());
    }

    @Transactional
    public boolean markDeleted(UUID objectId) {
        MaterialObjectEntity object = objects.find(objectId, true).orElse(null);
        if (object == null || !"CLEANUP_PENDING".equals(object.objectStatus())) {
            return false;
        }
        object.deleted();
        return true;
    }
}
