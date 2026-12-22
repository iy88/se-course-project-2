package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Counts complete model input including role/protocol overhead, text and inline images. */
public final class ContextMeter {
    private static final long REQUEST_OVERHEAD_TOKENS = 8L;
    private static final long MESSAGE_OVERHEAD_TOKENS = 8L;
    private static final long PART_OVERHEAD_TOKENS = 4L;
    private final TokenCounter counter;

    public ContextMeter(TokenCounter counter) {
        this.counter = Objects.requireNonNull(counter, "counter");
    }

    public QaViews.ContextUsage measure(List<RagMessage> messages, RagPipeline.ModelLimits limits) {
        Objects.requireNonNull(messages, "messages");
        Objects.requireNonNull(limits, "limits");
        long used = REQUEST_OVERHEAD_TOKENS;
        boolean upperBound = false;
        for (RagMessage message : messages) {
            used = add(used, MESSAGE_OVERHEAD_TOKENS);
            for (RagMessage.Part part : message.parts()) {
                used = add(used, PART_OVERHEAD_TOKENS);
                TokenCounter.Count count = count(part);
                used = add(used, count.tokens());
                upperBound |= count.kind() == QaPorts.CountKind.UPPER_BOUND;
            }
        }
        long effective = Math.min((long) limits.inputLimitTokens(),
                (long) limits.contextLimitTokens() - limits.maxOutputTokens());
        long remaining = Math.max(0L, effective - used);
        return new QaViews.ContextUsage(used, (long) limits.contextLimitTokens(), effective, remaining,
                (long) limits.maxOutputTokens(),
                upperBound ? QaPorts.CountKind.UPPER_BOUND.name() : QaPorts.CountKind.EXACT.name());
    }

    public QaViews.ContextUsage enforce(List<RagMessage> messages, RagPipeline.ModelLimits limits) {
        QaViews.ContextUsage usage = measure(messages, limits);
        long used = usage.usedInputTokens() == null ? Long.MAX_VALUE : usage.usedInputTokens();
        if (used > limits.inputLimitTokens()
                || used > (long) limits.contextLimitTokens() - limits.maxOutputTokens()) {
            throw new RagException(RagException.CONTEXT_LIMIT_EXCEEDED,
                    "The model input exceeds the configured context limits");
        }
        return usage;
    }

    public QaViews.ContextUsage measureCurrentPath(QaPorts.FrozenPath path, String systemPrompt,
            RagPipeline.ModelLimits limits) {
        Objects.requireNonNull(path, "path");
        List<RagMessage> messages = new ArrayList<>();
        messages.add(RagMessage.system(systemPrompt == null ? "" : systemPrompt));
        for (QaPorts.FrozenMessage message : path.orderedMessages()) {
            if (message == null) {
                continue;
            }
            String role = message.role() == null ? "" : message.role().toLowerCase(Locale.ROOT);
            if ("user".equals(role) || "assistant".equals(role)) {
                messages.add(new RagMessage(role, List.of(new RagMessage.TextPart(
                        message.text() == null ? "" : message.text()))));
            }
        }
        try {
            return measure(messages, limits);
        } catch (RagException unavailable) {
            if (RagException.CONTEXT_COUNT_UNAVAILABLE.equals(unavailable.code())) {
                return QaViews.ContextUsage.unavailable();
            }
            throw unavailable;
        }
    }

    private TokenCounter.Count count(RagMessage.Part part) {
        try {
            TokenCounter.Count value;
            if (part instanceof RagMessage.TextPart text) {
                value = counter.countText(text.text());
            } else if (part instanceof RagMessage.ImagePart image) {
                value = counter.countImage(image.mediaType(), image.content(), image.locator());
            } else {
                throw new RagException(RagException.CONTEXT_COUNT_UNAVAILABLE,
                        "Unsupported message part for token counting");
            }
            if (value == null || value.kind() == QaPorts.CountKind.UNAVAILABLE) {
                throw new RagException(RagException.CONTEXT_COUNT_UNAVAILABLE,
                        "Token counting returned no usable count");
            }
            return value;
        } catch (RagException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new RagException(RagException.CONTEXT_COUNT_UNAVAILABLE,
                    "Token counting is unavailable", failure);
        }
    }

    private static long add(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            throw new RagException(RagException.CONTEXT_COUNT_UNAVAILABLE,
                    "Token count overflow", overflow);
        }
    }
}
