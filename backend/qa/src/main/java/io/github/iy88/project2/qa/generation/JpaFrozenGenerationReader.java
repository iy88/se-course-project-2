package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaPorts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Frozen generation reader for the session slice. It validates every stored identity and the
 * contiguous context ordinal sequence without reading session-domain tables or entities.
 */
public final class JpaFrozenGenerationReader implements QaPorts.FrozenGenerationReader {
    private final QaGenerationRepository generations;
    private final QaGenerationContextRepository contexts;

    public JpaFrozenGenerationReader(QaGenerationRepository generations,
            QaGenerationContextRepository contexts) {
        this.generations = Objects.requireNonNull(generations, "generations");
        this.contexts = Objects.requireNonNull(contexts, "contexts");
    }

    @Override
    public Optional<QaPorts.GenerationSnapshot> findFrozenGeneration(UUID generationId) {
        if (generationId == null) {
            return Optional.empty();
        }
        Optional<QaGenerationEntity> found = generations.findById(generationId);
        if (found == null || found.isEmpty()) {
            return Optional.empty();
        }
        QaGenerationEntity generation = found.get();
        if (!validGeneration(generationId, generation)) {
            return Optional.empty();
        }
        List<QaGenerationContextEntity> rows =
                contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId);
        if (rows == null || rows.stream().anyMatch(Objects::isNull)) {
            return Optional.empty();
        }
        List<QaPorts.MessageRef> ordered = new ArrayList<>(rows.size());
        Set<UUID> seenVersions = new HashSet<>();
        for (int index = 0; index < rows.size(); index++) {
            QaPorts.MessageRef ref = toRef(rows.get(index), index, generation);
            if (ref == null || !seenVersions.add(ref.versionId())) {
                return Optional.empty();
            }
            ordered.add(ref);
        }
        var options = generation.generationOptions();
        return Optional.of(new QaPorts.GenerationSnapshot(generation.id(), generation.sessionId(),
                generation.actorId(), generation.questionVersionId(), generation.answerVersionId(),
                List.copyOf(ordered), options.requested().queryRewriteEnabled(),
                options.effective().queryRewriteEnabled()));
    }

    private static boolean validGeneration(UUID generationId, QaGenerationEntity generation) {
        return generation != null
                && generationId.equals(generation.id())
                && generation.sessionId() != null
                && generation.actorId() != null
                && generation.questionVersionId() != null
                && generation.answerVersionId() != null
                && generation.generationOptions() != null;
    }

    private static QaPorts.MessageRef toRef(QaGenerationContextEntity row, int expectedOrdinal,
            QaGenerationEntity generation) {
        if (row.generationId() == null || !row.generationId().equals(generation.id())
                || row.sessionId() == null || !row.sessionId().equals(generation.sessionId())
                || row.ordinal() != expectedOrdinal) {
            return null;
        }
        boolean hasQuestion = row.questionVersionId() != null;
        boolean hasAnswer = row.answerVersionId() != null;
        if (hasQuestion == hasAnswer) {
            return null;
        }
        return hasQuestion ? QaPorts.MessageRef.user(row.questionVersionId())
                : QaPorts.MessageRef.assistant(row.answerVersionId());
    }
}
