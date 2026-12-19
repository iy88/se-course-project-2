package io.github.iy88.project2.qa.projection;

import io.github.iy88.project2.model.AnswerUsage;
import io.github.iy88.project2.model.AnswerUsageReader;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.UUID;

/** Adapts model-owned answer attempt aggregation to the QA single-answer usage port. */
public final class AnswerUsageProjection implements QaPorts.UsageProjection {
    private final AnswerUsageReader reader;

    public AnswerUsageProjection(AnswerUsageReader reader) {
        this.reader = reader;
    }

    @Override
    public QaViews.QueryTokenUsage readAnswerUsage(UUID answerVersionId) {
        if (reader == null || answerVersionId == null) {
            return QaViews.QueryTokenUsage.unknown();
        }
        try {
            AnswerUsage usage = reader.read(answerVersionId);
            if (usage == null) {
                return QaViews.QueryTokenUsage.unknown();
            }
            return new QaViews.QueryTokenUsage(usage.inputTokens(), usage.outputTokens(),
                    usage.cacheHitInputTokens(), usage.inputStatus().name(),
                    usage.outputStatus().name(), usage.cacheHitStatus().name());
        } catch (RuntimeException unavailable) {
            return QaViews.QueryTokenUsage.unknown();
        }
    }
}
