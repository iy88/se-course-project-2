package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.rag.PromptAssembler;
import io.github.iy88.project2.qa.rag.RagMessage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Converts one actual provider message list into immutable trace messages. History references keep
 * their original version IDs so consecutive calls reuse the same message rows; only text and
 * ordered object IDs leave memory, never inline image bytes.
 */
public final class QaLlmTraceMessages {
    private QaLlmTraceMessages() {
    }

    public static List<QaPorts.LlmMessage> build(GenerationWorkContext context,
            List<RagMessage> messages, String stage) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(messages, "messages");
        if (messages.isEmpty()) {
            return List.of();
        }
        ParsedMessages parsed = parseMessages(messages);
        int currentQuestion = lastUserIndex(parsed.roles());
        List<QaPorts.MessageRef> historyRefs = historyReferences(context);
        int contextIndex = applicationContextIndex(parsed.roles(), stage, currentQuestion);
        TraceSlots slots = classifyMessages(parsed, stage, currentQuestion, contextIndex,
                context.questionVersionId());
        mapHistory(slots.historyIndexes, historyRefs, parsed.roles(), parsed.contents(),
                slots.sources, slots.versions, slots.messageIds);
        return toMessages(messages, parsed, slots);
    }

    private static ParsedMessages parseMessages(List<RagMessage> messages) {
        List<String> roles = new ArrayList<>(messages.size());
        List<String> contents = new ArrayList<>(messages.size());
        for (RagMessage message : messages) {
            Objects.requireNonNull(message, "message");
            roles.add(normalizeRole(message.role()));
            contents.add(message.text());
        }
        return new ParsedMessages(roles, contents);
    }

    private static int lastUserIndex(List<String> roles) {
        int currentQuestion = -1;
        for (int index = roles.size() - 1; index >= 0; index--) {
            if ("USER".equals(roles.get(index))) {
                currentQuestion = index;
                break;
            }
        }
        return currentQuestion;
    }

    private static List<QaPorts.MessageRef> historyReferences(GenerationWorkContext context) {
        List<QaPorts.MessageRef> historyRefs = new ArrayList<>();
        List<QaPorts.MessageRef> ordered = context.orderedContext();
        if (ordered == null) {
            return historyRefs;
        }
        for (QaPorts.MessageRef ref : ordered) {
            if (ref != null) {
                historyRefs.add(ref);
            }
        }
        if (!historyRefs.isEmpty()) {
            QaPorts.MessageRef last = historyRefs.getLast();
            if (last.role() != null && "USER".equalsIgnoreCase(last.role())) {
                historyRefs.removeLast();
            }
        }
        return historyRefs;
    }

    private static int applicationContextIndex(List<String> roles, String stage,
            int currentQuestion) {
        if ("GENERATE".equalsIgnoreCase(stage) && currentQuestion > 0
                && currentQuestion == roles.size() - 1
                && "USER".equals(roles.get(currentQuestion - 1))) {
            return currentQuestion - 1;
        }
        return -1;
    }

    private static TraceSlots classifyMessages(ParsedMessages parsed, String stage,
            int currentQuestion, int contextIndex, UUID questionVersionId) {
        int count = parsed.roles().size();
        TraceSlots slots = new TraceSlots(count);
        for (int index = 0; index < count; index++) {
            slots.classify(index, parsed.roles().get(index), parsed.contents().get(index), stage,
                    currentQuestion, contextIndex, questionVersionId);
        }
        return slots;
    }

    private static List<QaPorts.LlmMessage> toMessages(List<RagMessage> messages,
            ParsedMessages parsed, TraceSlots slots) {
        List<QaPorts.LlmMessage> result = new ArrayList<>(messages.size());
        int count = messages.size();
        for (int index = 0; index < count; index++) {
            result.add(toMessage(messages.get(index), index, parsed.roles(), parsed.contents(),
                    slots));
        }
        return List.copyOf(result);
    }

    private static QaPorts.LlmMessage toMessage(RagMessage message, int index, List<String> roles,
            List<String> contents, TraceSlots slots) {
        String role = roles.get(index);
        String content = contents.get(index);
        String source = slots.sources[index] == null ? "EFFECTIVE_INPUT" : slots.sources[index];
        UUID version = slots.versions[index];
        UUID messageId = slots.messageIds[index] != null ? slots.messageIds[index]
                : deterministicId(role, source, version, content);
        List<QaPorts.ObjectReference> references = references(message, messageId, index, content);
        return new QaPorts.LlmMessage(messageId, role, source, version, content, null, references);
    }

    private static void mapHistory(List<Integer> historyIndexes, List<QaPorts.MessageRef> refs,
            List<String> roles, List<String> contents, String[] sources, UUID[] versions,
            UUID[] messageIds) {
        if (historyIndexes.isEmpty()) {
            return;
        }
        int[] assignment = assignHistory(historyIndexes, refs, roles);
        for (int index = 0; index < historyIndexes.size(); index++) {
            int messageIndex = historyIndexes.get(index);
            int refPosition = assignment[index];
            QaPorts.MessageRef ref = refPosition >= 0 ? refs.get(refPosition) : null;
            applyHistoryMessage(messageIndex, roles.get(messageIndex), contents.get(messageIndex),
                    ref, sources, versions, messageIds);
        }
    }

    private static int[] assignHistory(List<Integer> historyIndexes, List<QaPorts.MessageRef> refs,
            List<String> roles) {
        int[] assignment = new int[historyIndexes.size()];
        Arrays.fill(assignment, -1);
        if (!alignBySuffix(historyIndexes, refs, roles, assignment)) {
            alignByRole(historyIndexes, refs, roles, assignment);
        }
        return assignment;
    }

    private static boolean alignBySuffix(List<Integer> historyIndexes,
            List<QaPorts.MessageRef> refs, List<String> roles, int[] assignment) {
        int needed = historyIndexes.size();
        if (refs.size() < needed) {
            return false;
        }
        int start = refs.size() - needed;
        if (!allMatch(start, historyIndexes, refs, roles)) {
            return false;
        }
        for (int index = 0; index < needed; index++) {
            assignment[index] = start + index;
        }
        return true;
    }

    private static void alignByRole(List<Integer> historyIndexes, List<QaPorts.MessageRef> refs,
            List<String> roles, int[] assignment) {
        int refIndex = refs.size() - 1;
        for (int index = historyIndexes.size() - 1; index >= 0 && refIndex >= 0; index--) {
            String role = roles.get(historyIndexes.get(index));
            while (refIndex >= 0 && !roleMatches(refs.get(refIndex), role)) {
                refIndex--;
            }
            if (refIndex >= 0) {
                assignment[index] = refIndex;
                refIndex--;
            }
        }
    }

    private static void applyHistoryMessage(int messageIndex, String role, String content,
            QaPorts.MessageRef ref, String[] sources, UUID[] versions, UUID[] messageIds) {
        if (ref == null || !roleMatches(ref, role)) {
            sources[messageIndex] = "EFFECTIVE_INPUT";
            messageIds[messageIndex] = deterministicId(role, sources[messageIndex], null, content);
            return;
        }
        String source = "USER".equals(role) ? "QUESTION_VERSION" : "ANSWER_VERSION";
        sources[messageIndex] = source;
        versions[messageIndex] = ref.versionId();
        messageIds[messageIndex] = ref.versionId() != null ? ref.versionId()
                : deterministicId(role, source, null, content);
    }

    private static boolean allMatch(int offset, List<Integer> indexes,
            List<QaPorts.MessageRef> refs, List<String> roles) {
        for (int index = 0; index < indexes.size(); index++) {
            if (!roleMatches(refs.get(offset + index), roles.get(indexes.get(index)))) {
                return false;
            }
        }
        return true;
    }

    private static boolean roleMatches(QaPorts.MessageRef ref, String role) {
        return ref.role() != null && role.equalsIgnoreCase(ref.role())
                && ref.versionId() != null;
    }

    private static List<QaPorts.ObjectReference> references(RagMessage message, UUID messageId,
            int messageOrdinal, String content) {
        List<QaPorts.ObjectReference> references = new ArrayList<>();
        int position = content.codePointCount(0, content.length());
        for (RagMessage.ImagePart image : message.images()) {
            if (image.objectId() == null) {
                throw new IllegalArgumentException("Image object reference requires objectId");
            }
            QaPorts.ObjectDomain domain = domain(image);
            if (domain == null) {
                throw new IllegalArgumentException("Image object reference requires source identity");
            }
            if (domain == QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL
                    || domain == QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE) {
                if (image.attachmentId() == null) {
                    throw new IllegalArgumentException("Attachment image requires attachmentId");
                }
            } else if (image.materialVersionId() == null || image.materialFileId() == null) {
                throw new IllegalArgumentException("Material image requires version and file");
            }
            references.add(new QaPorts.ObjectReference(image.objectId(), domain,
                    image.attachmentId(), image.materialId(), image.materialVersionId(),
                    image.materialFileId(), messageId, messageOrdinal, position, "CONTENT"));
        }
        return List.copyOf(references);
    }

    private static QaPorts.ObjectDomain domain(RagMessage.ImagePart image) {
        if (image.materialId() != null || image.materialVersionId() != null
                || image.materialFileId() != null) {
            return QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE;
        }
        if (image.attachmentId() != null) {
            String locator = image.locator();
            return locator != null && locator.startsWith("file=")
                    ? QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL
                    : QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE;
        }
        return null;
    }

    private static String normalizeRole(String role) {
        if (role == null) {
            throw new IllegalArgumentException("A message requires a role");
        }
        String normalized = role.trim().toUpperCase(Locale.ROOT);
        if (!"SYSTEM".equals(normalized) && !"USER".equals(normalized)
                && !"ASSISTANT".equals(normalized)) {
            throw new IllegalArgumentException("Unsupported message role");
        }
        return normalized;
    }

    private static UUID deterministicId(String role, String source, UUID versionId,
            String content) {
        String key = "qa-llm-message|" + role + "|" + source + "|"
                + (versionId == null ? "" : versionId) + "|" + content;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private static final class TraceSlots {
        private final String[] sources;
        private final UUID[] versions;
        private final UUID[] messageIds;
        private final List<Integer> historyIndexes = new ArrayList<>();

        private TraceSlots(int count) {
            sources = new String[count];
            versions = new UUID[count];
            messageIds = new UUID[count];
        }

        private void classify(int index, String role, String content, String stage,
                int currentQuestion, int contextIndex, UUID questionVersionId) {
            if ("SYSTEM".equals(role)) {
                sources[index] = "SYSTEM_TEMPLATE";
                messageIds[index] = deterministicId(role, sources[index], null, content);
            } else if (index == currentQuestion) {
                classifyQuestion(index, role, content, stage, questionVersionId);
            } else if (index == contextIndex) {
                sources[index] = "APPLICATION_CONTEXT";
                messageIds[index] = deterministicId(role, sources[index], null, content);
            } else {
                historyIndexes.add(index);
            }
        }

        private void classifyQuestion(int index, String role, String content, String stage,
                UUID questionVersionId) {
            if ("PLAN".equalsIgnoreCase(stage)
                    || !PromptAssembler.EMPTY_QUESTION_PLACEHOLDER.equals(content)) {
                sources[index] = "QUESTION_VERSION";
                versions[index] = questionVersionId;
                messageIds[index] = versions[index] != null ? versions[index]
                        : deterministicId(role, sources[index], null, content);
                return;
            }
            sources[index] = "EFFECTIVE_INPUT";
            versions[index] = questionVersionId;
            messageIds[index] = deterministicId(role, sources[index], versions[index], content);
        }
    }

    private record ParsedMessages(List<String> roles, List<String> contents) { }
}
