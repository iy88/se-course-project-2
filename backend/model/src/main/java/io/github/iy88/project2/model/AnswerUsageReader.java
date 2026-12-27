package io.github.iy88.project2.model;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reads aggregated provider-reported token usage for one answer version. */
@FunctionalInterface
public interface AnswerUsageReader {
    AnswerUsage read(UUID answerVersionId);

    default Map<UUID, AnswerUsage> readByAnswers(List<UUID> ids) {
        Map<UUID, AnswerUsage> result = new HashMap<>();
        ids.forEach(id -> result.put(id, read(id)));
        return result;
    }

    record GenerationReceipt(UUID callId, Long totalTokens, Long reasoningTokens) {
        public Long contextTokens(String thinkingLevel) {
            if (totalTokens == null || totalTokens <= 0 || thinkingLevel == null) {
                return null;
            }
            return switch (thinkingLevel) {
                case "OFF" -> totalTokens;
                case "LOW", "MEDIUM", "HIGH" -> reasoningTokens == null || reasoningTokens < 0
                        || reasoningTokens >= totalTokens ? null : totalTokens - reasoningTokens;
                default -> null;
            };
        }
    }

    /** Usage reported for the completed answer generation alone. Never aggregate stages. */
    default GenerationReceipt generationReceipt(UUID answerVersionId) {
        return null;
    }
}
