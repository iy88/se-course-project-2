package io.github.iy88.project2.material;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.material.extraction.MaterialExtractionRecovery;
import io.github.iy88.project2.material.extraction.MaterialExtractionRecoveryScheduler;
import io.github.iy88.project2.material.upload.MaterialCleanupRecovery;
import io.github.iy88.project2.material.upload.MaterialCleanupRecoveryScheduler;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MaterialTaskRecoverySchedulerTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void extractionRecoveryContinuesAfterOneCandidateFails() {
        MaterialExtractionRecovery recovery = mock(MaterialExtractionRecovery.class);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(recovery.candidates(NOW, 4)).thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("database")).when(recovery).recover(first, NOW);

        new MaterialExtractionRecoveryScheduler(recovery, CLOCK, 4).recover();

        verify(recovery).recover(first, NOW);
        verify(recovery).recover(second, NOW);
    }

    @Test
    void cleanupRecoveryContinuesAfterOneCandidateFails() {
        MaterialCleanupRecovery recovery = mock(MaterialCleanupRecovery.class);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(recovery.candidates(NOW, 8)).thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("database")).when(recovery).recover(first, NOW);

        new MaterialCleanupRecoveryScheduler(recovery, CLOCK, 8).recover();

        verify(recovery).recover(first, NOW);
        verify(recovery).recover(second, NOW);
    }

    @Test
    void candidateReadFailureDoesNotRecordAnyIndividualRecovery() {
        MaterialExtractionRecovery recovery = mock(MaterialExtractionRecovery.class);
        when(recovery.candidates(NOW, 4)).thenThrow(new IllegalStateException("database"));
        MaterialCleanupRecovery cleanup = mock(MaterialCleanupRecovery.class);
        when(cleanup.candidates(NOW, 8)).thenThrow(new IllegalStateException("database"));

        new MaterialExtractionRecoveryScheduler(recovery, CLOCK, 4).recover();
        new MaterialCleanupRecoveryScheduler(cleanup, CLOCK, 8).recover();

        verify(recovery, never()).recover(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(cleanup, never()).recover(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
