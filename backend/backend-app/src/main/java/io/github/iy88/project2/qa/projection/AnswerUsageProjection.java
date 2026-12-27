package io.github.iy88.project2.qa.projection;

import io.github.iy88.project2.model.AnswerUsage;
import io.github.iy88.project2.model.AnswerUsageReader;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Adapts model-owned answer attempt aggregation to the QA usage port. */
public final class AnswerUsageProjection implements QaPorts.UsageProjection {
    private final AnswerUsageReader reader;

    public AnswerUsageProjection(AnswerUsageReader reader) {
        this.reader = Objects.requireNonNull(reader);
    }

    @Override
    public QaViews.QueryTokenUsage readAnswerUsage(UUID answerVersionId) {
        AnswerUsage usage = Objects.requireNonNull(reader.read(Objects.requireNonNull(answerVersionId)));
        return view(usage);
    }

    @Override
    public Map<UUID, QaViews.QueryTokenUsage> usageByAnswer(List<UUID> ids) {
        Map<UUID, QaViews.QueryTokenUsage> result = new HashMap<>();
        reader.readByAnswers(ids).forEach((id, usage) -> result.put(id, view(usage)));
        return result;
    }

    private static QaViews.QueryTokenUsage view(AnswerUsage usage) {
        return new QaViews.QueryTokenUsage(usage.inputTokens(), usage.outputTokens(),
                usage.cacheHitInputTokens(), usage.inputStatus().name(),
                usage.outputStatus().name(), usage.cacheHitStatus().name());
    }
}
