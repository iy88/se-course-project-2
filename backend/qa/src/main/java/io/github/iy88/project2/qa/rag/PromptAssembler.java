package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionPassage;
import io.github.iy88.project2.qa.prompt.ContextPrompts;
import io.github.iy88.project2.qa.prompt.QaPrompts;
import io.github.iy88.project2.qa.QaPorts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Controlled prompt template and message assembler. Background context is rendered as versioned,
 * escaped data in separate user-role messages; the original user question always stays last.
 */
public final class PromptAssembler {
    public static final int PROMPT_VERSION = ContextPrompts.VERSION;
    public static final String EMPTY_QUESTION_PLACEHOLDER = QaPrompts.attachmentOnly();
    public static final String SYSTEM_PROMPT = QaPrompts.system();

    public static String escape(String value) {
        return QaPrompts.escape(value);
    }

    List<RagMessage> assemble(List<QaPorts.FrozenMessage> history, String question,
            OriginContext origin, Map<Integer, PromptMedia.Block> attachments, RagContext rag,
            RagPipeline.EvidenceStatus status, List<String> uncoveredFacts, PromptMedia.Block evidence) {
        return append(List.of(), history, question, origin, attachments, rag, status, uncoveredFacts, evidence, List.of());
    }

    List<RagMessage> append(List<RagMessage> prefix, List<QaPorts.FrozenMessage> history,
            String question, OriginContext origin, Map<Integer, PromptMedia.Block> attachments,
            RagContext rag, RagPipeline.EvidenceStatus status, List<String> uncoveredFacts,
            PromptMedia.Block evidence, List<SectionPassage> sections) {
        List<RagMessage> messages = new ArrayList<>(prefix);
        if (prefix.isEmpty()) {
            messages.add(RagMessage.system(SYSTEM_PROMPT));
            messages.add(RagMessage.context(ContextPrompts.origin(origin), List.of()));
        }
        for (int index = 0; index < history.size(); index++) {
            QaPorts.FrozenMessage message = history.get(index);
            appendAttachmentMessage(messages, attachments.get(index));
            switch (message.role().toLowerCase(Locale.ROOT)) {
                case "user" -> messages.add(questionMessage(message.text()));
                case "assistant" -> messages.add(RagMessage.assistant(message.text()));
                default -> throw new IllegalArgumentException("Unsupported history role");
            }
        }
        appendAttachmentMessage(messages, attachments.get(history.size()));
        // Empty retrieval is the system default. An absent block applies to this turn only.
        if (status != RagPipeline.EvidenceStatus.EMPTY || !uncoveredFacts.isEmpty()
                || !evidence.context().notices().isEmpty() || !evidence.images().isEmpty()) {
            messages.add(RagMessage.context(ContextPrompts.evidence(rag, status, uncoveredFacts,
                    sections, evidence.context()), evidence.images()));
        }
        messages.add(questionMessage(question));
        return List.copyOf(messages);
    }

    static RagMessage questionMessage(String text) {
        if (text == null || text.isBlank()) {
            return new RagMessage("user", List.of(new RagMessage.TextPart(EMPTY_QUESTION_PLACEHOLDER)),
                    RagMessage.Kind.ATTACHMENT_ONLY);
        }
        return RagMessage.user(text, List.of());
    }

    private static void appendAttachmentMessage(List<RagMessage> messages, PromptMedia.Block block) {
        if (block != null) {
            messages.add(RagMessage.context(ContextPrompts.attachments(block.context()), block.images()));
        }
    }
}
