package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Real current-path context meter. It counts the fixed system prompt, effective history and a
 * pending user question through the shared {@link ContextMeter}. Path content is read only via
 * the public {@link PathContextReader}; missing session, attachment or counting dependencies
 * fail closed instead of exposing partial or fabricated usage.
 */
public final class PathContextMeter implements QaPorts.ContextMeter {
    public static final String SYSTEM_PROMPT = "You are Project2's question-answering assistant. "
            + "Use the conversation and cite only evidence that is actually sent.";
    private final PathContextReader pathReader;
    private final ContextMeter meter;
    private final String systemPrompt;
    private final RagPipeline.ModelLimits limits;

    public PathContextMeter(PathContextReader pathReader, String systemPrompt,
            RagPipeline.ModelLimits limits) {
        // Current-path messages are text-only; an unexpected image overflows and fails closed.
        this(pathReader, new Utf8UpperBoundTokenCounter(Long.MAX_VALUE), systemPrompt, limits);
    }

    public PathContextMeter(PathContextReader pathReader, TokenCounter counter,
            String systemPrompt, RagPipeline.ModelLimits limits) {
        this.pathReader = pathReader;
        this.meter = new ContextMeter(Objects.requireNonNull(counter, "counter"));
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt;
        this.limits = limits;
    }

    @Override
    public QaViews.ContextUsage measure(UUID sessionId, List<QaPorts.MessageRef> orderedPath,
            String pendingQuestionText, List<UUID> pendingAttachmentIds) {
        if (pathReader == null || limits == null || sessionId == null || orderedPath == null) {
            return QaViews.ContextUsage.unavailable();
        }
        if (pendingAttachmentIds != null && !pendingAttachmentIds.isEmpty()) {
            // Pending attachments need the attachment slice's authorized media read. Fail closed
            // rather than undercounting tokens until a public token source is available.
            return QaViews.ContextUsage.unavailable();
        }
        QaPorts.FrozenPath path;
        try {
            path = pathReader.readCurrentPath(sessionId, List.copyOf(orderedPath));
        } catch (RuntimeException unavailable) {
            return QaViews.ContextUsage.unavailable();
        }
        if (path == null || path.orderedMessages() == null) {
            return QaViews.ContextUsage.unavailable();
        }
        try {
            List<QaPorts.FrozenMessage> messages = new ArrayList<>(path.orderedMessages());
            if (pendingQuestionText != null && !pendingQuestionText.isBlank()) {
                messages.add(new QaPorts.FrozenMessage("USER", null, pendingQuestionText,
                        List.of()));
            }
            QaPorts.FrozenPath effective = new QaPorts.FrozenPath(path.ownerId(), path.origin(),
                    path.historyRevision(), messages, path.attachmentIds(), path.orderedRefs());
            QaViews.ContextUsage usage = meter.measureCurrentPath(effective, systemPrompt, limits);
            return usage == null ? QaViews.ContextUsage.unavailable() : usage;
        } catch (RuntimeException unavailable) {
            return QaViews.ContextUsage.unavailable();
        }
    }
}
