package io.github.iy88.project2.model;

import java.util.UUID;

/** Reads aggregated provider-reported token usage for one answer version. */
@FunctionalInterface
public interface AnswerUsageReader {
    AnswerUsage read(UUID answerVersionId);

    record GenerationReceipt(UUID callId, String provider, String model, Long input) { }

    /** Input reported for the completed answer generation alone. Never aggregate stages. */
    default GenerationReceipt generationReceipt(UUID answerVersionId) {
        return null;
    }
}
