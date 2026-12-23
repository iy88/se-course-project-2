package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Read-only option projections backed by the frozen columns on qa_generation. */
public final class JpaGenerationOptionsReader implements QaPorts.GenerationOptionsReader {
    private final QaGenerationRepository generations;
    private final QaGenerationOptions.Policy policy;

    public JpaGenerationOptionsReader(QaGenerationRepository generations,
            QaGenerationOptions.Policy policy) {
        this.generations = Objects.requireNonNull(generations, "generations");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public Optional<QaGenerationOptions.Resolved> findResolvedByGeneration(UUID generationId) {
        if (generationId == null) {
            return Optional.empty();
        }
        return generations.findById(generationId).map(QaGenerationEntity::generationOptions);
    }

    @Override
    public QaGenerationOptions.Resolved resolve(QaGenerationOptions.Request requested) {
        return QaGenerationOptions.resolve(requested, policy);
    }

    @Override
    public Optional<QaViews.GenerationOptionsView> readByAnswer(UUID answerVersionId) {
        if (answerVersionId == null) {
            return Optional.empty();
        }
        return generations.findByAnswerVersionId(answerVersionId)
                .map(generation -> QaGenerationOptions.view(generation.generationOptions()));
    }

    @Override
    public Map<UUID, QaViews.GenerationOptionsView> readByAnswers(Collection<UUID> answerVersionIds) {
        if (answerVersionIds == null || answerVersionIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = answerVersionIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, QaViews.GenerationOptionsView> result = new LinkedHashMap<>();
        for (QaGenerationEntity generation : generations.findByAnswerVersionIdIn(ids)) {
            result.put(generation.answerVersionId(),
                    QaGenerationOptions.view(generation.generationOptions()));
        }
        return Map.copyOf(result);
    }

    @Override
    public QaViews.GenerationCapabilitiesView capabilities() {
        return QaGenerationOptions.capabilities(policy);
    }
}
