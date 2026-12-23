package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import java.util.List;
import java.util.UUID;

/**
 * Port implemented by the attachment/source media slice. It resolves authorized frozen media into
 * bounded inline bytes for one model request. Object keys, URLs and credentials never cross it.
 */
public interface QaMediaPort {
    record EvidenceLocator(String evidenceId, UUID materialId, UUID materialVersionId,
            UUID materialFileId, QaPorts.Locator locator) {
        public EvidenceLocator {
            if (evidenceId == null || materialVersionId == null || locator == null) {
                throw new IllegalArgumentException("An evidence locator requires its identity and locator");
            }
        }
    }

    record MediaBudget(int maxItems, long maxItemBytes, long maxTotalBytes) {
        public MediaBudget {
            if (maxItems < 0 || maxItemBytes < 0 || maxTotalBytes < 0) {
                throw new IllegalArgumentException("Media budget values must not be negative");
            }
        }
    }

    record InlineMedia(UUID imageId, UUID objectId, UUID attachmentId, UUID materialId,
            UUID materialVersionId, UUID materialFileId, String mediaType, String locator,
            byte[] content) {
        public InlineMedia {
            if (imageId == null) {
                throw new IllegalArgumentException("Inline media requires an image ID");
            }
            if (mediaType == null || !mediaType.toLowerCase().startsWith("image/")) {
                throw new IllegalArgumentException("Inline media must have an image media type");
            }
            if (content == null || content.length == 0) {
                throw new IllegalArgumentException("Inline media requires non-empty bytes");
            }
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }

        @Override
        public String toString() {
            return "InlineMedia[imageId=" + imageId + ", mediaType=" + mediaType + ", bytes="
                    + content.length + "]";
        }
    }

    record TextSegment(UUID attachmentId, UUID objectId, String filename, String text) {
        public TextSegment {
            if (text == null) {
                throw new IllegalArgumentException("A text segment requires text");
            }
        }

    }

    record MissingMedia(UUID attachmentId, String evidenceId, UUID mediaId, String reason) {
        public MissingMedia {
            if (attachmentId == null && evidenceId == null && mediaId == null) {
                throw new IllegalArgumentException("A missing media notice requires a source identity");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("A missing media notice requires a reason");
            }
        }
    }

    record PreparedMedia(List<InlineMedia> images, List<TextSegment> textSegments,
            List<MissingMedia> missing) {
        public PreparedMedia {
            images = images == null ? List.of() : List.copyOf(images);
            textSegments = textSegments == null ? List.of() : List.copyOf(textSegments);
            missing = missing == null ? List.of() : List.copyOf(missing);
        }

        public static PreparedMedia empty() {
            return new PreparedMedia(List.of(), List.of(), List.of());
        }
    }

    PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators, MediaBudget budget);

    PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
            List<QaPorts.AttachmentRef> attachments, MediaBudget budget);
}
