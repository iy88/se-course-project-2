package io.github.iy88.project2.material.version;

import java.util.UUID;

/** Latest activation fields read after the material and version locks are held. */
public record MaterialActivationFact(
        UUID materialId,
        String materialName,
        long sourceRevision,
        boolean restrictNewBinding,
        UUID currentMaintainerId,
        UUID versionId,
        String fileSetFingerprint,
        UUID fileId,
        UUID objectId,
        String mediaType) { }
