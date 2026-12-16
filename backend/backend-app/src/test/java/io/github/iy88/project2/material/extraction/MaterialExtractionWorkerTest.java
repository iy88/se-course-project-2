package io.github.iy88.project2.material.extraction;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class MaterialExtractionWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    @Test
    void scanOnlyAsksForAttemptsWhoseBackoffWindowElapsed() {
        MaterialExtractions extractions = mock(MaterialExtractions.class);
        MaterialExtractionRepository repository = mock(MaterialExtractionRepository.class);
        UUID versionId = UUID.randomUUID();
        MaterialExtractionEntity attempt = new MaterialExtractionEntity(UUID.randomUUID(), versionId,
                UUID.randomUUID(), "fingerprint", 1, NOW);
        when(repository.waiting(NOW, 7)).thenReturn(List.of(attempt));

        new MaterialExtractionWorker(extractions, repository, Clock.fixed(NOW, ZoneOffset.UTC), 7).scan();

        verify(repository).waiting(NOW, 7);
        verify(extractions).run(versionId, 1, NOW);
    }
}
