package io.github.iy88.project2.qa.access;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentEntity;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentLifecycle;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectEntity;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentObjectState;
import io.github.iy88.project2.qa.attachment.QaAttachmentRepository;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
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
    private final QaAttachmentLifecycle lifecycle;
    private final Clock clock;
    private final CoursePorts.HistoryAccess courses;

    public QaDependencyAccess(QaPorts.ContentReader contentReader, MaterialSourcePorts materials,
            QaAttachmentRepository attachments, QaAttachmentObjectRepository objects,
            QaAttachmentLifecycle lifecycle, Clock clock, CoursePorts.HistoryAccess courses) {
        this.courses = courses;
        this.contentReader = contentReader;
        this.materials = materials;
        this.attachments = attachments;
        this.objects = objects;
        this.lifecycle = lifecycle;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public QaPorts.ProbeStamp probe(QaPorts.DependencySet dependencies) {
        if (dependencies == null) {
            throw QaAttachmentFailure.unavailable();
        }
        try {
            Set<UUID> versions = contentReader.sentVersionIds(answerIds(dependencies));
            Resolution resolution = inspect(dependencies, true, versions);
            String fingerprint = fingerprint(resolution.digest());
            if (resolution.historicalStorageMissing()) {
                fingerprint = "missing:" + fingerprint + ":" + fingerprint(resolution.bindingDigest());
            }
            return new QaPorts.ProbeStamp(fingerprint, resolution.newAttachmentStorageMissing(), versions);
        } catch (RuntimeException unavailable) {
            if (unavailable instanceof QaAttachmentFailure failure) {
                throw failure;
            }
            throw QaAttachmentFailure.unavailable();
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSourcesInTx(QaPorts.ProbeStamp stamp, List<UUID> currentMaterialIds) {
        materials.lockSources(List.copyOf(stamp.historyVersionIds()), currentMaterialIds);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public QaPorts.DependencyResult validateLockedDependenciesInTx(QaPorts.DependencySet dependencies,
            QaPorts.ProbeStamp stamp) {
        if (dependencies == null || stamp == null || stamp.fingerprint() == null) {
            return new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE,
                    "DEPENDENCY_STAMP_MISSING");
        }
        try {
            var history = contentReader.historySources(dependencies.sessionId(), answerIds(dependencies));
            // A different set cannot be authorized by the locks taken from this probe.
            if (!stamp.historyVersionIds().equals(history.versions())) {
                return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "DEPENDENCY_CHANGED");
            }
            Resolution resolution = inspect(dependencies, false, history.versions());
            if (resolution.invalid()) {
                return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, resolution.reason());
            }
            if (!currentPublications(dependencies, history)) {
                return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "COURSE_CONTENT_UNAVAILABLE");
            }
            return verifyStamp(stamp.fingerprint(), resolution);
        } catch (RuntimeException unavailable) {
            return new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE, "DEPENDENCY_UNAVAILABLE");
        }
    }

    private static QaPorts.DependencyResult verifyStamp(String expected, Resolution resolution) {
        if (expected.startsWith("missing:")) {
            int separator = expected.indexOf(':', "missing:".length());
            if (separator > "missing:".length()
                    && fingerprint(resolution.bindingDigest()).equals(expected.substring(separator + 1))) {
                return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "DEPENDENCY_MISSING");
            }
        } else if (fingerprint(resolution.digest()).equals(expected)) {
            return QaPorts.DependencyResult.valid();
        }
        return new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "DEPENDENCY_CHANGED");
    }

    private boolean currentPublications(QaPorts.DependencySet dependencies, QaPorts.HistorySources history) {
        Set<CoursePorts.ActiveCourseIdentity> expected = new HashSet<>(history.publications());
        for (var ref : dependencies.currentSections()) {
            expected.add(new CoursePorts.ActiveCourseIdentity(ref.courseId(), ref.contentId(), ref.publicationEpoch()));
        }
        return expected.isEmpty() || courses.lockAndCheckPublications(expected);
    }

    private Resolution inspect(QaPorts.DependencySet dependencies, boolean probeStorage,
            Set<UUID> versions) {
        StringBuilder digest = new StringBuilder();
        StringBuilder bindingDigest = new StringBuilder();
        List<UUID> sortedMaterials = new ArrayList<>(versions);
        sortedMaterials.sort(UUID::compareTo);
        MaterialScan materialScan = scanMaterials(sortedMaterials, digest, bindingDigest);
        String reason = materialScan.reason();

        List<UUID> attachmentIds = new ArrayList<>(new LinkedHashSet<>(dependencies.attachmentIds()));
        attachmentIds.sort(UUID::compareTo);
        Map<UUID, QaAttachmentEntity> rows = new HashMap<>();
        if (!attachmentIds.isEmpty()) {
            List<QaAttachmentEntity> attachmentRows = probeStorage
                    ? attachments.findOwned(dependencies.sessionId(), new HashSet<>(attachmentIds))
                    : attachments.lockOwned(dependencies.sessionId(), new HashSet<>(attachmentIds));
            for (QaAttachmentEntity row : attachmentRows) {
                rows.put(row.id(), row);
            }
        }
        boolean invalid = materialScan.invalid();
        boolean historicalStorageMissing = false;
        boolean newAttachmentStorageMissing = false;
        for (UUID attachmentId : attachmentIds) {
            AttachmentProbe probe = probeAttachment(rows.get(attachmentId), probeStorage);
            digest.append("a:").append(attachmentId).append(':').append(probe.available()).append(':')
                    .append(probe.checksum()).append(';');
            bindingDigest.append("a:").append(attachmentId).append(':').append(probe.binding()).append(';');
            if (!probe.available()) {
                invalid = true;
                if (dependencies.newAttachmentIds().contains(attachmentId)) {
                    newAttachmentStorageMissing |= probe.storageMissing();
                    reason = QaPorts.DependencyResult.NEW_ATTACHMENT_UNAVAILABLE;
                } else {
                    historicalStorageMissing |= probe.storageMissing();
                }
                if (reason == null) {
                    reason = "ATTACHMENT_UNAVAILABLE";
                }
            }
        }
        return new Resolution(invalid, historicalStorageMissing, newAttachmentStorageMissing, reason,
                digest.toString(), bindingDigest.toString());
    }

    private MaterialScan scanMaterials(List<UUID> sortedMaterials, StringBuilder digest,
            StringBuilder bindingDigest) {
        String reason = null;
        boolean invalid = false;
        if (sortedMaterials.isEmpty()) {
            return new MaterialScan(null, false);
        }
        var availability = materials.openability(sortedMaterials);
        for (UUID versionId : sortedMaterials) {
            MaterialSourcePorts.Openable openable = availability.get(versionId);
            if (!openable.openable()) {
                invalid = true;
                if (reason == null) {
                    reason = openable.reasonCode();
                }
            }
            digest.append("m:").append(versionId).append(':').append(openable.openable()).append(';');
            bindingDigest.append("m:").append(versionId).append(':').append(openable.openable()).append(';');
        }
        return new MaterialScan(reason, invalid);
    }

    private record MaterialScan(String reason, boolean invalid) { }

    private AttachmentProbe probeAttachment(QaAttachmentEntity row, boolean probeStorage) {
        if (row == null) {
            return new AttachmentProbe(false, false, null, "none");
        }
        String binding = row.objectId() + ":" + row.expiresAt();
        if (!row.availableAt(clock.instant())) {
            return new AttachmentProbe(false, false, null, binding);
        }
        QaAttachmentObjectEntity object = row.objectId() == null ? null
                : objects.findById(row.objectId()).orElse(null);
        if (object == null || object.objectState() != QaAttachmentObjectState.CONFIRMED) {
            if (probeStorage) {
                lifecycle.confirmMissing(row, object, clock.instant());
            }
            return new AttachmentProbe(false, probeStorage, null, binding + ":object:missing");
        }
        if (object.checksum() == null) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        if (!probeStorage) {
            return new AttachmentProbe(row.availableAt(clock.instant()), false, object.checksum(),
                    boundObject(object, row.expiresAt()));
        }
        QaAttachmentStorage.ObjectMeta meta = lifecycle.probe(object).orElse(null);
        if (meta == null) {
            lifecycle.confirmMissing(row, object, clock.instant());
            return new AttachmentProbe(false, true, object.checksum(), boundObject(object, row.expiresAt()));
        }
        Instant cutoff = lifecycle.synchronizeExpiry(row, meta.expiresAt());
        boolean available = cutoff == null || cutoff.isAfter(clock.instant());
        return new AttachmentProbe(available, false, object.checksum(), boundObject(object, cutoff));
    }

    private static String boundObject(QaAttachmentObjectEntity object, Instant cutoff) {
        return object.id() + ":" + cutoff + ":object:" + object.checksum() + ":" + object.objectState();
    }

    private record AttachmentProbe(boolean available, boolean storageMissing, String checksum, String binding) { }

    private static List<UUID> answerIds(QaPorts.DependencySet dependencies) {
        return dependencies.path().stream().filter(ref -> ref != null && "ASSISTANT".equals(ref.role()))
                .map(QaPorts.MessageRef::versionId).distinct().toList();
    }

    private static String fingerprint(String digest) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(digest.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }

    private record Resolution(boolean invalid, boolean historicalStorageMissing, boolean newAttachmentStorageMissing,
            String reason, String digest,
            String bindingDigest) { }
}
