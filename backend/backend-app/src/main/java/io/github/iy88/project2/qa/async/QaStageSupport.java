package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.GenerationStageFingerprints;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository.StagePath;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

final class QaStageSupport {
    private QaStageSupport() {
    }

    static QaGenerationEntity lockGeneration(StagePath path, QaPorts.QaMutationPort mutations,
            QaGenerationRepository generations) {
        if (path == null || !mutations.lockStagePath(path.sessionId(), path.actorId(),
                path.questionId(), path.answerId())) {
            return null;
        }
        return generations.findLocked(path.generationId(), path.sessionId())
                .filter(row -> row.actorId().equals(path.actorId())
                        && row.questionVersionId().equals(path.questionId())
                        && row.answerVersionId().equals(path.answerId()))
                .orElse(null);
    }

    static boolean runningClaim(QaStageClaim claim, QaGenerationEntity generation,
            QaGenerationModelStageEntity stage) {
        return generation != null && stage != null && generationMatches(generation, stage)
                && stage.taskState() == QaGenerationModelStageEntity.TaskState.RUNNING
                && stage.stage() == claim.stage() && stage.stageRevision() == claim.stageRevision()
                && stage.executionEpoch() == claim.executionEpoch()
                && stage.itemId().equals(claim.itemId());
    }

    static boolean generationMatches(QaGenerationEntity generation,
            QaGenerationModelStageEntity stage) {
        return !generation.terminal() && generation.state() == GenerationState.RUNNING
                && stage.generationId().equals(generation.id())
                && stage.taskId().equals(generation.activeModelTaskId())
                && stage.stageRevision() == generation.stageRevision()
                && stage.stage() == generation.stage()
                && stage.executionEpoch() == generation.executionEpoch();
    }

    static Instant deadline(QaGenerationEntity generation) {
        return generation.executionDeadline() != null
                && generation.executionDeadline().isBefore(generation.generationDeadline())
                ? generation.executionDeadline() : generation.generationDeadline();
    }

    static QaPorts.DependencySet dependencies(QaStageClaim claim, QaPorts.FrozenPath path) {
        Set<UUID> attachmentIds = path.attachmentIds() == null ? Set.of() : path.attachmentIds();
        return new QaPorts.DependencySet(claim.actorId(), claim.sessionId(), claim.orderedContext(), attachmentIds);
    }

    static void validateVector(float[] vector) {
        if (vector == null) {
            throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false);
        }
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false);
            }
        }
    }

    static String planFingerprint(QaStageClaim claim, QaPorts.FrozenPath path,
            QaGenerationBridgeSettings settings) {
        return GenerationStageFingerprints.plan(claim.generationId(),
                RagPipeline.currentQuestion(path), path.historyRevision(), claim.orderedContext(),
                settings.planProfile());
    }
}
