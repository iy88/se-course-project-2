package io.github.iy88.project2.qa.access;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentEntity;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectEntity;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectState;
import io.github.iy88.project2.qa.attachment.QaAttachmentRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Probes and revalidates current material versions and temporary attachments used by one QA
 * operation. Provider HEAD checks happen only in probe, outside the caller transaction.
 */
@Service
public class QaDependencyAccess implements QaPorts.DependencyAccess {
    private final QaPorts.ContentReader contentReader;
    private final MaterialSourcePorts materials;
    private final QaAttachmentRepository attachments;
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentStorage storage;
    private final Clock clock;

    public QaDependencyAccess(QaPorts.ContentReader contentReader, MaterialSourcePorts materials,
            QaAttachmentRepository attachments, QaAttachmentObjectRepository objects,
            QaAttachmentStorage storage, Clock clock) {
        this.contentReader = contentReader;
        this.materials = materials;
        this.attachments = attachments;
        this.objects = objects;
        this.storage = storage;
        this.clock = clock;
    }

    @Override
    public QaPorts.ProbeStamp probe(QaPorts.DependencySet dependencies) {
        if (dependencies == null) {
            throw QaAttachmentFailure.unavailable();
        }
        Instant now = clock.instant();
        try {
            Resolution resolution = inspect(dependencies, now, true);
            String fingerprint = fingerprint(resolution.digest());
            if (resolution.storageMissing()) {
                return new QaPorts.ProbeStamp("missing:" + fingerprint);
            }
            return new QaPorts.ProbeStamp(fingerprint);
        } catch (RuntimeException unavailable) {
            if (unavailable instanceof QaAttachmentFailure failure) {
                throw failure;
            }
            throw QaAttachmentFailure.unavailable();
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSourcesInTx(QaPorts.DependencySet dependencies) {
        if (dependencies == null) {
            return;
        }
        Set<UUID> materialVersions = materialVersions(dependencies);
        materials.lockSources(new ArrayList<>(materialVersions));
        if (!dependencies.attachmentIds().isEmpty()) {
            attachments.lockOwned(dependencies.sessionId(), dependencies.attachmentIds());
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public QaPorts.DependencyResult validateLockedDependenciesInTx(QaPorts.DependencySet dependencies,
            QaPorts.ProbeStamp stamp) {
        if (dependencies == null || stamp == null || stamp.fingerprint() == null) {
            return new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE,
                    "DEPENDENCY_STAMP_MISSING");
        }
        if (stamp.fingerprint().startsWith("missing:")) {
            return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "DEPENDENCY_MISSING");
        }
        try {
            Resolution resolution = inspect(dependencies, clock.instant(), false);
            if (resolution.invalid()) {
                return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, resolution.reason());
            }
            if (!fingerprint(resolution.digest()).equals(stamp.fingerprint())) {
                return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "DEPENDENCY_CHANGED");
            }
            return QaPorts.DependencyResult.valid();
        } catch (RuntimeException unavailable) {
            return new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE, "DEPENDENCY_UNAVAILABLE");
        }
    }

    private Resolution inspect(QaPorts.DependencySet dependencies, Instant now, boolean probeStorage) {
        StringBuilder digest = new StringBuilder();
        boolean invalid = false;
        boolean storageMissing = false;
        String reason = null;
        Set<UUID> materialVersions = materialVersions(dependencies);
        List<UUID> sortedMaterials = new ArrayList<>(materialVersions);
        sortedMaterials.sort(UUID::compareTo);
        for (UUID versionId : sortedMaterials) {
            MaterialSourcePorts.Openable openable = materials.isOpenable(versionId);
            if (!openable.openable()) {
                invalid = true;
                reason = openable.reasonCode();
            }
            digest.append("m:").append(versionId).append(':').append(openable.openable()).append(';');
        }
        List<UUID> attachmentIds = new ArrayList<>(new LinkedHashSet<>(dependencies.attachmentIds()));
        attachmentIds.sort(UUID::compareTo);
        Map<UUID, QaAttachmentEntity> rows = new HashMap<>();
        if (!attachmentIds.isEmpty()) {
            for (QaAttachmentEntity row : attachments.findOwned(dependencies.sessionId(),
                    new HashSet<>(attachmentIds))) {
                rows.put(row.id(), row);
            }
        }
        for (UUID attachmentId : attachmentIds) {
            QaAttachmentEntity row = rows.get(attachmentId);
            boolean available = row != null && row.availableAt(now);
            String checksum = null;
            if (available) {
                QaAttachmentObjectEntity object = objects.findById(row.objectId()).orElse(null);
                if (object == null || object.objectState() != QaAttachmentObjectState.CONFIRMED
                        || object.checksum() == null) {
                    available = false;
                } else {
                    checksum = object.checksum();
                    if (probeStorage) {
                        try {
                            if (storage.stat(object.immutableKey()).isEmpty()) {
                                storageMissing = true;
                                available = false;
                            }
                        } catch (IOException unavailable) {
                            throw QaAttachmentFailure.storageUnavailable();
                        }
                    }
                }
            }
            if (!available) {
                invalid = true;
                if (reason == null) {
                    reason = "ATTACHMENT_UNAVAILABLE";
                }
            }
            digest.append("a:").append(attachmentId).append(':').append(available).append(':')
                    .append(checksum).append(';');
        }
        return new Resolution(invalid, storageMissing, reason, digest.toString());
    }

    private Set<UUID> materialVersions(QaPorts.DependencySet dependencies) {
        Set<UUID> versions = new LinkedHashSet<>();
        for (QaPorts.MessageRef ref : dependencies.path()) {
            if (ref == null || !"ASSISTANT".equals(ref.role())) {
                continue;
            }
            for (QaPorts.CitationRecord citation : contentReader.citationsByAnswer(ref.versionId())) {
                if (citation != null && citation.materialVersionId() != null) {
                    versions.add(citation.materialVersionId());
                }
            }
        }
        return versions;
    }

    private static String fingerprint(String digest) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(digest.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }

    private record Resolution(boolean invalid, boolean storageMissing, String reason, String digest) { }
}
