package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaStageProgressionTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

    @Test
    void advancesMonotonicallyInClaimedExecutionAndRejectsStaleEpochs() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
        UUID session = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        QaGenerationEntity entity = QaGenerationEntity.queued(UUID.randomUUID(), session, question, answer,
                UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(120), NOW);
        assertThat(entity.startExecution(0, 1, NOW, NOW.plusSeconds(60))).isTrue();
        when(mutations.lockForGeneration(session, entity.id(), answer))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        when(repository.findLocked(entity.id(), session)).thenReturn(Optional.of(entity));
        JpaStageProgression progression = new JpaStageProgression(java.util.function.Supplier::get,
                repository, mutations);
        GenerationWorkContext context = new GenerationWorkContext(entity.id(), session, entity.actorId(),
                entity.accessLevel(), question, answer, entity.requestId(), List.of(), GenerationStage.ACCEPTED,
                0, 1, 1, entity.streamAttemptId(), 1L, 0L, NOW, NOW.plusSeconds(120), NOW.plusSeconds(60));

        progression.enter(context, GenerationStage.PLAN);
        progression.enter(context, GenerationStage.PLAN);
        progression.enter(context, GenerationStage.RETRIEVAL);
        progression.enter(context, GenerationStage.QUERY_EMBEDDING);

        assertThat(entity.stage()).isEqualTo(GenerationStage.RETRIEVAL);
        assertThat(entity.stageRevision()).isEqualTo(2);
        GenerationWorkContext stale = new GenerationWorkContext(entity.id(), session, entity.actorId(),
                entity.accessLevel(), question, answer, entity.requestId(), List.of(), GenerationStage.ACCEPTED,
                2, 1, 2, entity.streamAttemptId(), 1L, 0L, NOW, NOW.plusSeconds(120), NOW.plusSeconds(60));
        assertThatThrownBy(() -> progression.enter(stale, GenerationStage.GENERATE))
                .isInstanceOf(GenerationWorkFailure.class)
                .extracting(failure -> ((GenerationWorkFailure) failure).failureCode())
                .isEqualTo(QaGenerationWork.STALE_GENERATION);
    }
}
