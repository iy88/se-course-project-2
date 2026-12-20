package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Builds structured, versioned context records without exposing internal identifiers. */
public final class ContextBuilder {
    public static final int CONTEXT_VERSION = 1;

    public record AttachmentInput(QaPorts.AttachmentRef ref,
            AttachmentContext.Provenance provenance) {
        public AttachmentInput {
            if (ref == null || ref.attachmentId() == null) {
                throw new IllegalArgumentException("An attachment input requires its reference");
            }
            if (provenance == null) {
                throw new IllegalArgumentException("An attachment input requires its provenance");
            }
        }
    }

    public record BuiltContext(OriginContext origin, RagContext rag,
            AttachmentContext attachments) {
        public BuiltContext {
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(rag, "rag");
            Objects.requireNonNull(attachments, "attachments");
        }
    }

    public OriginContext origin(QaPorts.OriginSnapshot snapshot) {
        return OriginContext.from(snapshot);
    }

    public RagContext rag(List<RagEvidence> sentEvidence,
            Map<String, List<Integer>> imageNumbersByEvidence) {
        return RagContext.from(sentEvidence, imageNumbersByEvidence);
    }

    public AttachmentContext attachments(List<AttachmentInput> inputs,
            List<QaMediaPort.TextSegment> textSegments,
            Map<UUID, List<Integer>> imageNumbersByAttachment,
            List<QaMediaPort.MissingMedia> missing, Map<UUID, String> filenames) {
        Objects.requireNonNull(inputs, "inputs");
        Objects.requireNonNull(textSegments, "textSegments");
        Objects.requireNonNull(imageNumbersByAttachment, "imageNumbersByAttachment");
        Objects.requireNonNull(missing, "missing");
        Map<UUID, String> knownFilenames = filenames == null ? Map.of() : filenames;
        Map<UUID, List<String>> texts = new LinkedHashMap<>();
        for (QaMediaPort.TextSegment segment : textSegments) {
            if (segment == null || segment.attachmentId() == null) {
                continue;
            }
            texts.computeIfAbsent(segment.attachmentId(), ignored -> new ArrayList<>())
                    .add(segment.text());
        }
        List<AttachmentContext.Entry> entries = new ArrayList<>();
        for (AttachmentInput input : inputs) {
            if (input == null) {
                continue;
            }
            QaPorts.AttachmentRef ref = input.ref();
            List<String> parts = texts.getOrDefault(ref.attachmentId(), List.of());
            String filename = ref.filename() == null || ref.filename().isBlank()
                    ? knownFilenames.getOrDefault(ref.attachmentId(), "") : ref.filename();
            entries.add(new AttachmentContext.Entry(input.provenance(), filename,
                    ref.mediaType() == null ? "" : ref.mediaType(), String.join("\n", parts),
                    imageNumbersByAttachment.getOrDefault(ref.attachmentId(), List.of())));
        }
        return new AttachmentContext(CONTEXT_VERSION, entries,
                notices(inputs, missing, knownFilenames));
    }

    private static List<AttachmentContext.Notice> notices(List<AttachmentInput> inputs,
            List<QaMediaPort.MissingMedia> missing, Map<UUID, String> knownFilenames) {
        Map<UUID, String> names = new LinkedHashMap<>(knownFilenames);
        for (AttachmentInput input : inputs) {
            if (input != null) {
                names.putIfAbsent(input.ref().attachmentId(), input.ref().filename());
            }
        }
        Map<String, AttachmentContext.Notice> notices = new LinkedHashMap<>();
        for (QaMediaPort.MissingMedia item : missing) {
            if (item != null) {
                var notice = notice(item, names);
                notices.putIfAbsent(notice.kind() + "|" + notice.filename() + "|" + notice.reason(),
                        notice);
            }
        }
        return List.copyOf(notices.values());
    }

    private static AttachmentContext.Notice notice(QaMediaPort.MissingMedia item,
            Map<UUID, String> filenames) {
        if (item.attachmentId() != null) {
            return new AttachmentContext.Notice(AttachmentContext.Notice.Kind.ATTACHMENT,
                    filenames.get(item.attachmentId()), item.reason());
        }
        var kind = item.evidenceId() == null ? AttachmentContext.Notice.Kind.MEDIA
                : AttachmentContext.Notice.Kind.EVIDENCE;
        return new AttachmentContext.Notice(kind, null, item.reason());
    }

    public BuiltContext build(QaPorts.OriginSnapshot origin, List<RagEvidence> sentEvidence,
            List<AttachmentInput> attachments, List<QaMediaPort.TextSegment> textSegments,
            List<QaMediaPort.MissingMedia> missing,
            Map<String, List<Integer>> imageNumbersByEvidence,
            Map<UUID, List<Integer>> imageNumbersByAttachment, Map<UUID, String> filenames) {
        return new BuiltContext(origin(origin), rag(sentEvidence, imageNumbersByEvidence),
                attachments(attachments, textSegments, imageNumbersByAttachment, missing,
                        filenames));
    }

    /** Maps image identifiers to 1-based positions in the actual outbound image list. */
    public static Map<UUID, List<Integer>> imageNumbers(List<QaMediaPort.InlineMedia> images) {
        Map<UUID, List<Integer>> byId = new LinkedHashMap<>();
        if (images == null) {
            return byId;
        }
        for (int index = 0; index < images.size(); index++) {
            QaMediaPort.InlineMedia image = images.get(index);
            if (image != null) {
                byId.computeIfAbsent(image.imageId(), ignored -> new ArrayList<>()).add(index + 1);
            }
        }
        return byId;
    }

    /** Maps attachment identifiers to 1-based positions in the actual outbound image list. */
    public static Map<UUID, List<Integer>> imageNumbersByAttachment(
            List<QaMediaPort.InlineMedia> images) {
        Map<UUID, List<Integer>> byId = new LinkedHashMap<>();
        if (images == null) {
            return byId;
        }
        for (int index = 0; index < images.size(); index++) {
            QaMediaPort.InlineMedia image = images.get(index);
            if (image != null && image.attachmentId() != null) {
                byId.computeIfAbsent(image.attachmentId(), ignored -> new ArrayList<>())
                        .add(index + 1);
            }
        }
        return byId;
    }

    /** Stable set used by tests and callers without exposing ordering concerns. */
    public static Set<UUID> attachmentIds(List<AttachmentInput> inputs) {
        Set<UUID> ids = new LinkedHashSet<>();
        if (inputs != null) {
            for (AttachmentInput input : inputs) {
                if (input != null) {
                    ids.add(input.ref().attachmentId());
                }
            }
        }
        return ids;
    }
}
