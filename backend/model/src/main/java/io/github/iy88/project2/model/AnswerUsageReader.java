package io.github.iy88.project2.model;

import java.util.UUID;

/** Reads aggregated provider-reported token usage for one answer version. */
@FunctionalInterface
public interface AnswerUsageReader {
    AnswerUsage read(UUID answerVersionId);
}
