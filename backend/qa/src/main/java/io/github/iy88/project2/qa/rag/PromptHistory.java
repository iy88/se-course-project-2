package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Replays the successful parent request, keeping only the public assistant channel. */
public final class PromptHistory {
    public interface Reader {
        List<QaPorts.LlmMessage> inputs(UUID session, UUID answer);
        List<QaPorts.CitationRecord> sources(UUID answer);
    }

    record Prefix(List<RagMessage> messages, List<QaMediaPort.InlineMedia> images,
            List<QaPorts.FrozenMessage> suffix) { }

    private final Reader reader;
    private final QaMediaPort media;

    public PromptHistory(Reader reader, QaMediaPort media) {
        this.reader = reader;
        this.media = media;
    }

    Prefix restore(UUID actor, UUID session, List<QaPorts.FrozenMessage> history,
            RagPipeline.Budget limits, Instant now) {
        int last = history.size() - 1;
        while (last >= 0 && !"ASSISTANT".equalsIgnoreCase(history.get(last).role())) {
            last--;
        }
        if (last < 0) {
            return new Prefix(List.of(), List.of(), history);
        }
        var tail = history.get(last);
        var inputs = reader.inputs(session, tail.versionId());
        var path = history.subList(0, last + 1);
        validatePath(inputs, path);
        var available = images(actor, session, path, inputs, limits, now);
        List<RagMessage> messages = new ArrayList<>();
        List<QaMediaPort.InlineMedia> ordered = new ArrayList<>();
        for (var input : inputs) {
            List<RagMessage.ImagePart> parts = new ArrayList<>();
            for (var ref : input.objectReferences()) {
                var item = available.get(ref.objectId());
                if (item == null || !matches(item, ref)) {
                    throw new RagException(RagException.MEDIA_UNAVAILABLE, "Historical media unavailable");
                }
                if (item.content().length > limits.maxMediaItemBytes()) {
                    throw new RagException(RagException.CONTEXT_LIMIT_EXCEEDED, "Historical image exceeds budget");
                }
                ordered.add(item);
                parts.add(new RagMessage.ImagePart(item.imageId(), item.objectId(), item.attachmentId(),
                        item.materialId(), item.materialVersionId(), item.materialFileId(),
                        item.mediaType(), item.locator(), item.content()));
            }
            messages.add(message(input, parts));
        }
        long bytes = ordered.stream().mapToLong(image -> image.content().length).sum();
        if (ordered.size() > limits.maxMediaItems() || bytes > limits.maxMediaTotalBytes()) {
            throw new RagException(RagException.CONTEXT_LIMIT_EXCEEDED, "Historical media exceed budget");
        }
        messages.add(RagMessage.assistant(tail.text()));
        return new Prefix(List.copyOf(messages), List.copyOf(ordered), history.subList(last + 1, history.size()));
    }

    private static boolean matches(QaMediaPort.InlineMedia item, QaPorts.ObjectReference ref) {
        return java.util.Objects.equals(item.attachmentId(), ref.attachmentId())
                && java.util.Objects.equals(item.materialVersionId(), ref.materialVersionId())
                && java.util.Objects.equals(item.materialFileId(), ref.materialFileId())
                && java.util.Objects.equals(item.materialId(), ref.materialId());
    }

    private static RagMessage message(QaPorts.LlmMessage input, List<RagMessage.ImagePart> parts) {
        return switch (input.source()) {
            case "SYSTEM_TEMPLATE" -> RagMessage.system(input.content());
            case "APPLICATION_CONTEXT" -> RagMessage.context(input.content(), parts);
            case "ASSISTANT_OUTPUT", "ANSWER_VERSION" -> RagMessage.assistant(input.content());
            case "QUESTION_VERSION" -> RagMessage.user(input.content(), List.of());
            case "EFFECTIVE_INPUT" -> PromptAssembler.questionMessage("");
            default -> throw invalid();
        };
    }

    private static void validatePath(List<QaPorts.LlmMessage> inputs, List<QaPorts.FrozenMessage> path) {
        if (inputs == null || inputs.size() < 3 || !"SYSTEM_TEMPLATE".equals(inputs.getFirst().source())
                || !PromptAssembler.SYSTEM_PROMPT.equals(inputs.getFirst().content())
                || !"APPLICATION_CONTEXT".equals(inputs.get(1).source())) {
            throw invalid();
        }
        int index = 0;
        for (var input : inputs.subList(1, inputs.size())) {
            if ("APPLICATION_CONTEXT".equals(input.source())) {
                continue;
            }
            if (index >= path.size() - 1 || !input.objectReferences().isEmpty()) {
                throw invalid();
            }
            validateMessage(input, path.get(index++));
        }
        if (index != path.size() - 1 || !"USER".equalsIgnoreCase(inputs.getLast().role())
                || "APPLICATION_CONTEXT".equals(inputs.getLast().source())) {
            throw invalid();
        }
    }

    private static void validateMessage(QaPorts.LlmMessage input, QaPorts.FrozenMessage expected) {
        boolean placeholder = "USER".equals(expected.role()) && expected.text().isBlank();
        String text = placeholder ? PromptAssembler.EMPTY_QUESTION_PLACEHOLDER : expected.text();
        if (!expected.role().equalsIgnoreCase(input.role()) || !text.equals(input.content())
                || (!placeholder && !expected.versionId().equals(input.sourceVersionId()))) {
            throw invalid();
        }
    }

    private Map<UUID, QaMediaPort.InlineMedia> images(UUID actor, UUID session,
            List<QaPorts.FrozenMessage> path, List<QaPorts.LlmMessage> inputs,
            RagPipeline.Budget limits, Instant now) {
        var refs = inputs.stream().flatMap(m -> m.objectReferences().stream()).toList();
        var attachments = new java.util.LinkedHashMap<UUID, QaPorts.AttachmentRef>();
        List<QaMediaPort.EvidenceLocator> locators = new ArrayList<>();
        for (var entry : path) {
            if ("USER".equalsIgnoreCase(entry.role())) {
                for (var ref : entry.attachments()) {
                    if (!"AVAILABLE".equals(ref.availabilityAt(now))) {
                        throw new RagException(RagException.MEDIA_UNAVAILABLE, "Historical attachment unavailable");
                    }
                    attachments.putIfAbsent(ref.attachmentId(), ref);
                }
            } else if (refs.stream().anyMatch(ref -> ref.materialVersionId() != null)) {
                for (var source : reader.sources(entry.versionId())) {
                    for (var locator : source.locators()) {
                        locators.add(new QaMediaPort.EvidenceLocator(source.citationId().toString(),
                                source.materialId(), source.materialVersionId(), source.materialFileId(), locator));
                    }
                }
            }
        }
        Map<UUID, QaMediaPort.InlineMedia> result = new HashMap<>();
        var budget = new QaMediaPort.MediaBudget(limits.maxMediaItems(), limits.maxMediaItemBytes(),
                limits.maxMediaTotalBytes());
        if (refs.stream().anyMatch(ref -> ref.attachmentId() != null)) {
            media.readForGeneration(actor, session, List.copyOf(attachments.values()), budget)
                    .images().forEach(image -> result.put(image.objectId(), image));
        }
        if (!locators.isEmpty()) {
            media.readForEvidence(actor, locators, budget).images()
                    .forEach(image -> result.put(image.objectId(), image));
        }
        return result;
    }

    private static RagException invalid() {
        return new RagException(RagException.INVALID_PATH, "Parent request is missing or belongs to another branch");
    }
}
