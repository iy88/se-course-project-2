package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaGenerationOptions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaStagePayloadCleanupTest {
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationModelStageRepository stages =
            mock(QaGenerationModelStageRepository.class);
    private final QaStagePayloadCleanup cleanup = new QaStagePayloadCleanup(generations, stages);

    @Test
    void clearsWorkingPayloadOnlyAfterGenerationIsTerminal() {
        UUID generationId = UUID.randomUUID();
        QaGenerationEntity running = QaGenerationEntity.queued(generationId, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT,
                UUID.randomUUID(), "hash", NOW.plusSeconds(60), NOW,
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        when(generations.findById(generationId)).thenReturn(Optional.of(running));

        assertThat(cleanup.clearWorkingPayloadInTx(generationId, NOW)).isZero();
        verify(stages, never()).clearResultPayloads(generationId, NOW);

        running.startExecution(0, 1, NOW, NOW.plusSeconds(30));
        running.complete(GenerationState.FAILED, NOW.plusSeconds(1), 0, 1);
        when(stages.clearResultPayloads(generationId, NOW.plusSeconds(2))).thenReturn(2, 0);

        assertThat(cleanup.clearWorkingPayloadInTx(generationId, NOW.plusSeconds(2))).isEqualTo(2);
        assertThat(cleanup.clearWorkingPayloadInTx(generationId, NOW.plusSeconds(2))).isZero();
    }

    @Test
    void ignoresMissingGeneration() {
        UUID generationId = UUID.randomUUID();
        when(generations.findById(generationId)).thenReturn(Optional.empty());
        assertThat(cleanup.clearWorkingPayloadInTx(generationId, NOW)).isZero();
        verify(stages, never()).clearResultPayloads(generationId, NOW);
    }
}
