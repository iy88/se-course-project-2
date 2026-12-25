package io.github.iy88.project2.qa.rag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Restores chronological presentation after the current-first media budget has been applied. */
final class PromptMedia {
    record Block(AttachmentContext context, List<RagMessage.ImagePart> images) { }

    private final Map<Integer, Group> turns = new TreeMap<>();
    private final Group evidence = new Group();
    private final List<QaMediaPort.InlineMedia> orderedImages;

    PromptMedia(Map<UUID, Integer> owners, List<ContextBuilder.AttachmentInput> inputs,
            List<QaMediaPort.InlineMedia> images, List<QaMediaPort.TextSegment> segments,
            List<QaMediaPort.MissingMedia> missing) {
        Map<UUID, List<QaMediaPort.InlineMedia>> byAttachment = new HashMap<>();
        for (var image : images) {
            if (image.attachmentId() == null) {
                evidence.images.add(image);
            } else {
                byAttachment.computeIfAbsent(image.attachmentId(), ignored -> new ArrayList<>()).add(image);
            }
        }
        for (var input : inputs) {
            UUID id = input.ref().attachmentId();
            Group turn = group(owners, id);
            turn.inputs.add(input);
            turn.images.addAll(byAttachment.getOrDefault(id, List.of()));
        }
        for (var segment : segments) {
            group(owners, segment.attachmentId()).segments.add(segment);
        }
        for (var item : missing) {
            group(owners, item.attachmentId()).missing.add(item);
        }
        List<QaMediaPort.InlineMedia> ordered = new ArrayList<>();
        turns.values().forEach(group -> ordered.addAll(group.images));
        ordered.addAll(evidence.images);
        orderedImages = List.copyOf(ordered);
    }

    private Group group(Map<UUID, Integer> owners, UUID attachmentId) {
        if (attachmentId == null) {
            return evidence;
        }
        return turns.computeIfAbsent(owners.get(attachmentId), ignored -> new Group());
    }

    List<QaMediaPort.InlineMedia> images() {
        return orderedImages;
    }

    Map<Integer, Block> attachments(ContextBuilder builder, Map<UUID, String> filenames, int offset) {
        Map<UUID, List<Integer>> numbers = new HashMap<>();
        ContextBuilder.imageNumbersByAttachment(orderedImages).forEach((id, positions) ->
                numbers.put(id, positions.stream().map(n -> n + offset).toList()));
        Map<Integer, Block> result = new TreeMap<>();
        turns.forEach((index, group) -> result.put(index, new Block(
                builder.attachments(group.inputs, group.segments, numbers, group.missing, filenames),
                group.parts())));
        return result;
    }

    Block evidence(ContextBuilder builder) {
        return new Block(builder.attachments(List.of(), List.of(), Map.of(), evidence.missing,
                Map.of()), evidence.parts());
    }

    private static final class Group {
        private final List<ContextBuilder.AttachmentInput> inputs = new ArrayList<>();
        private final List<QaMediaPort.InlineMedia> images = new ArrayList<>();
        private final List<QaMediaPort.TextSegment> segments = new ArrayList<>();
        private final List<QaMediaPort.MissingMedia> missing = new ArrayList<>();

        private List<RagMessage.ImagePart> parts() {
            return images.stream()
                    .map(image -> new RagMessage.ImagePart(image.imageId(), image.objectId(),
                            image.attachmentId(), image.materialId(), image.materialVersionId(),
                            image.materialFileId(), image.mediaType(), image.locator(), image.content()))
                    .toList();
        }
    }
}
