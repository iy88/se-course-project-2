package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.qa.prompt.QaPrompts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.rag.ContextMeter;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Builds a token-bounded text-only planning prompt without attachment bytes or object keys. */
final class QaPlanPrompt {
    private static final int MAX_HISTORY_MESSAGES = 6;

    private QaPlanPrompt() {
    }

    record Built(List<RagMessage> messages, long inputTokens) { }

    static Built build(QaPorts.FrozenPath path, String question, QaGenerationBridgeSettings settings) {
        PlanSettings plan = settings.planSettings();
        RagPipeline.ModelLimits limits = new RagPipeline.ModelLimits(
                plan.maxInputTokens() + plan.maxOutputTokens(), plan.maxInputTokens(),
                plan.maxOutputTokens());
        ContextMeter meter = new ContextMeter(settings.tokenCounter());
        RagMessage system = RagMessage.system(QaPrompts.plan(plan.maxSubqueries()));
        RagMessage current = RagMessage.user(question, List.of());
        Long base = measure(meter, List.of(system, current), limits);
        if (base == null) {
            return null;
        }
        List<RagMessage> history = history(path);
        List<RagMessage> chosen = new ArrayList<>();
        Long currentTokens = base;
        for (int index = history.size() - 1; index >= 0 && chosen.size() < MAX_HISTORY_MESSAGES; index--) {
            List<RagMessage> candidate = new ArrayList<>(chosen);
            candidate.addFirst(history.get(index));
            List<RagMessage> messages = new ArrayList<>();
            messages.add(system);
            messages.addAll(candidate);
            messages.add(current);
            Long measured = measure(meter, messages, limits);
            if (measured == null) {
                break;
            }
            chosen = candidate;
            currentTokens = measured;
        }
        List<RagMessage> messages = new ArrayList<>();
        messages.add(system);
        messages.addAll(chosen);
        messages.add(current);
        return new Built(List.copyOf(messages), currentTokens);
    }

    private static List<RagMessage> history(QaPorts.FrozenPath path) {
        List<QaPorts.FrozenMessage> ordered = path.orderedMessages() == null
                ? List.of() : path.orderedMessages();
        // The retrieval query may include a practice topic. The path always ends with the raw user turn.
        int currentIndex = ordered.size() - 1;
        while (currentIndex >= 0 && ordered.get(currentIndex) == null) {
            currentIndex--;
        }
        if (currentIndex < 0 || !"user".equalsIgnoreCase(ordered.get(currentIndex).role())) {
            return List.of();
        }
        List<RagMessage> history = new ArrayList<>();
        for (int index = 0; index < currentIndex; index++) {
            QaPorts.FrozenMessage message = ordered.get(index);
            if (message == null || message.text() == null || message.text().isBlank()) {
                continue;
            }
            String role = message.role() == null ? "" : message.role().toLowerCase(Locale.ROOT);
            if ("user".equals(role)) {
                history.add(RagMessage.user(message.text(), List.of()));
            } else if ("assistant".equals(role)) {
                history.add(RagMessage.assistant(message.text()));
            }
        }
        return List.copyOf(history);
    }

    private static Long measure(ContextMeter meter, List<RagMessage> messages,
            RagPipeline.ModelLimits limits) {
        try {
            return meter.enforce(messages, limits).usedInputTokens();
        } catch (RagException failure) {
            if (RagException.CONTEXT_LIMIT_EXCEEDED.equals(failure.code())) {
                return null;
            }
            throw failure;
        }
    }
}
