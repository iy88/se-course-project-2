package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/** Only preflight estimates pending input. Public snapshots use the completed tail's receipt. */
public final class PathContextMeter implements QaPorts.ContextMeter {
    public static final String SYSTEM_PROMPT = PromptAssembler.SYSTEM_PROMPT;
    private final Function<UUID, Long> retainedTokens;
    private final PathContextReader pathReader;
    private final ContextMeter meter;
    private final String systemPrompt;
    private final RagPipeline.ModelLimits thinkingLimits;
    private final Long nonThinkingInputLimitTokens;

    public PathContextMeter(PathContextReader pathReader, String systemPrompt,
            RagPipeline.ModelLimits limits) {
        this(pathReader, systemPrompt, limits, null);
    }

    public PathContextMeter(PathContextReader pathReader, String systemPrompt,
            RagPipeline.ModelLimits thinkingLimits, RagPipeline.ModelLimits nonThinkingLimits) {
        this(pathReader, systemPrompt, thinkingLimits, nonThinkingLimits, null);
    }

    public PathContextMeter(PathContextReader pathReader, String systemPrompt,
            RagPipeline.ModelLimits thinkingLimits, RagPipeline.ModelLimits nonThinkingLimits,
            Function<UUID, Long> retainedTokens) {
        // Current-path messages are text-only; an unexpected image overflows and fails closed.
        this(pathReader, new Utf8UpperBoundTokenCounter(Long.MAX_VALUE), systemPrompt, thinkingLimits,
                nonThinkingLimits, retainedTokens);
    }

    public PathContextMeter(PathContextReader pathReader, TokenCounter counter,
            String systemPrompt, RagPipeline.ModelLimits limits) {
        this(pathReader, counter, systemPrompt, limits, null, null);
    }

    private PathContextMeter(PathContextReader pathReader, TokenCounter counter, String systemPrompt,
            RagPipeline.ModelLimits thinkingLimits, RagPipeline.ModelLimits nonThinkingLimits,
            Function<UUID, Long> retainedTokens) {
        this.retainedTokens = retainedTokens;
        this.pathReader = pathReader;
        this.meter = new ContextMeter(Objects.requireNonNull(counter, "counter"));
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt;
        this.thinkingLimits = thinkingLimits;
        this.nonThinkingInputLimitTokens = nonThinkingLimits == null ? null
                : nonThinkingLimits.effectiveInputLimitTokens();
    }

    @Override
    public QaViews.ContextUsage measure(UUID sessionId, List<QaPorts.MessageRef> orderedPath,
            String pendingQuestionText, List<UUID> pendingAttachmentIds) {
        if (retainedTokens == null || thinkingLimits == null || sessionId == null
                || orderedPath == null || orderedPath.isEmpty() || pendingQuestionText != null
                || (pendingAttachmentIds != null && !pendingAttachmentIds.isEmpty())) {
            return QaViews.ContextUsage.unavailable();
        }
        QaPorts.MessageRef tail = orderedPath.getLast();
        if (!"ASSISTANT".equals(tail.role()) || tail.versionId() == null) {
            return QaViews.ContextUsage.unavailable();
        }
        Long used = retainedTokens.apply(tail.versionId());
        if (used == null || used <= 0 || used > thinkingLimits.contextLimitTokens()) {
            return QaViews.ContextUsage.unavailable();
        }
        long limit = thinkingLimits.effectiveInputLimitTokens();
        return new QaViews.ContextUsage(used, (long) thinkingLimits.contextLimitTokens(),
                limit, Math.max(0L, limit - used), (long) thinkingLimits.maxOutputTokens(),
                "EXACT", nonThinkingInputLimitTokens);
    }

    @Override
    public QaPorts.ContextPreflight preflight(UUID sessionId, List<QaPorts.MessageRef> orderedPath,
            String pendingQuestionText, List<UUID> pendingAttachmentIds) {
        QaViews.ContextUsage known = measureKnown(sessionId, orderedPath, pendingQuestionText);
        if (known == null || "UNAVAILABLE".equals(known.countKind())) {
            return new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.UNAVAILABLE, known);
        }
        if (pendingAttachmentIds != null && !pendingAttachmentIds.isEmpty()) {
            return new QaPorts.ContextPreflight(
                    QaPorts.ContextPreflightDisposition.DEFERRED_ATTACHMENT, known);
        }
        return new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.READY, known);
    }

    private QaViews.ContextUsage measureKnown(UUID sessionId, List<QaPorts.MessageRef> orderedPath,
            String pendingQuestionText) {
        if (pathReader == null || thinkingLimits == null || sessionId == null || orderedPath == null) {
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
                    path.historyRevision(), messages, path.attachmentIds(), path.orderedRefs(),
                    path.requestedQueryRewriteEnabled(), path.effectiveQueryRewriteEnabled());
            QaViews.ContextUsage usage = meter.measureCurrentPath(effective, systemPrompt, thinkingLimits);
            if (nonThinkingInputLimitTokens == null || usage.usedInputTokens() == null) {
                return usage;
            }
            return new QaViews.ContextUsage(usage.usedInputTokens(), usage.contextLimitTokens(),
                    usage.effectiveInputLimitTokens(), usage.remainingInputTokens(), usage.maxOutputTokens(),
                    usage.countKind(), nonThinkingInputLimitTokens);
        } catch (RuntimeException unavailable) {
            return QaViews.ContextUsage.unavailable();
        }
    }
}
