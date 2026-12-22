package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Inline media adapter for the generation worker: temporary attachments and exact evidence images. */
@Service
public class QaAttachmentMediaPort implements QaMediaPort {
    private final QaAttachmentExtractionService extraction;
    private final MaterialSourcePorts materials;

    public QaAttachmentMediaPort(QaAttachmentExtractionService extraction, MaterialSourcePorts materials) {
        this.extraction = extraction;
        this.materials = materials;
    }

    @Override
    public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators, MediaBudget budget) {
        if (locators == null || locators.isEmpty()) {
            return PreparedMedia.empty();
        }
        List<InlineMedia> images = new ArrayList<>();
        List<MissingMedia> missing = new ArrayList<>();
        long totalBytes = 0;
        for (EvidenceLocator locator : locators) {
            if (locator == null) {
                continue;
            }
            requireLocatorSource(locator);
            totalBytes = appendLocatorImages(locator, budget, totalBytes, images, missing);
        }
        return new PreparedMedia(images, List.of(), missing);
    }

    private void requireLocatorSource(EvidenceLocator locator) {
        MaterialSourcePorts.Openable openable = materials.isOpenable(locator.materialVersionId());
        MaterialSourcePorts.VersionSnapshot snapshot = materials.findVersionSnapshot(locator.materialVersionId())
                .orElse(null);
        if (!openable.openable() || snapshot == null
                || (locator.materialId() != null && !locator.materialId().equals(snapshot.materialId()))
                || (locator.materialFileId() != null
                        && !locator.materialFileId().equals(snapshot.fileId()))) {
            throw QaAttachmentFailure.unavailable();
        }
    }

    private long appendLocatorImages(EvidenceLocator locator, MediaBudget budget, long totalBytes,
            List<InlineMedia> images, List<MissingMedia> missing) {
        String unitRef = locator.locator() == null ? null : locator.locator().unitRef();
        for (MaterialSourcePorts.EvidenceImage image : materials.evidenceImages(locator.materialVersionId(),
                locator.materialFileId(), unitRef)) {
            if (image.sizeBytes() > budget.maxItemBytes()) {
                missing.add(new MissingMedia(null, locator.evidenceId(), image.imageId(),
                        "MEDIA_ITEM_TOO_LARGE"));
                continue;
            }
            if (images.size() >= budget.maxItems()
                    || totalBytes + image.sizeBytes() > budget.maxTotalBytes()) {
                missing.add(new MissingMedia(null, locator.evidenceId(), image.imageId(),
                        "MEDIA_BUDGET_EXCEEDED"));
                continue;
            }
            byte[] content = readVerifiedEvidenceImage(locator, image);
            if (content == null) {
                missing.add(new MissingMedia(null, locator.evidenceId(), image.imageId(),
                        "MEDIA_IMAGE_MISSING"));
                continue;
            }
            if (content.length > budget.maxItemBytes()
                    || images.size() >= budget.maxItems()
                    || totalBytes + content.length > budget.maxTotalBytes()) {
                missing.add(new MissingMedia(null, locator.evidenceId(), image.imageId(),
                        images.size() >= budget.maxItems() || totalBytes + content.length > budget.maxTotalBytes()
                                ? "MEDIA_BUDGET_EXCEEDED" : "MEDIA_ITEM_TOO_LARGE"));
                continue;
            }
            images.add(new InlineMedia(image.imageId(), image.objectId(), null, image.materialId(),
                    image.materialVersionId(), image.materialFileId(), image.mediaType(), image.locator(), content));
            totalBytes += content.length;
        }
        return totalBytes;
    }

    private byte[] readVerifiedEvidenceImage(EvidenceLocator locator, MaterialSourcePorts.EvidenceImage image) {
        byte[] content;
        try {
            content = materials.readImage(locator.materialVersionId(), locator.materialFileId(),
                    image.objectId(), image.sizeBytes()).orElse(null);
        } catch (IOException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        if (content == null || content.length != image.sizeBytes() || content.length == 0
                || !checksum(content).equalsIgnoreCase(image.checksum())) {
            return null;
        }
        return content;
    }

    @Override
    public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
            List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
        return extraction.prepareMedia(actorId, sessionId, attachments, budget);
    }

    private static String checksum(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
