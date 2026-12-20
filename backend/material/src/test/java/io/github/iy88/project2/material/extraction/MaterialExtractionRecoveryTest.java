package io.github.iy88.project2.material.extraction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MaterialExtractionRecoveryTest {
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialExtractionRepository extractions = mock(MaterialExtractionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialExtractions service = mock(MaterialExtractions.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    private final MaterialExtractionRecovery recovery = new MaterialExtractionRecovery(extractions, files, versions,
            service, tasks, 120_000, 30_000);
    private final MaterialVersionEntity version = version();
    private final MaterialFileEntity file = confirmedFile();
    private final String fingerprint = MaterialExtractions.fingerprint(FILE, OBJECT);

    @BeforeEach
    void setup() {
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
    }

    @Test
    void dispatchesAnUnfinishedConfirmedFileWhenNoTaskExists() {
        MaterialExtractionEntity attempt = stubAttempt(attempt());

        assertTrue(recovery.recover(VERSION, NOW));

        verify(tasks).extraction(VERSION, attempt.attempt(), 1, NOW);
    }

    @Test
    void doesNotCreateAnotherDispatchWhileTheLatestTaskIsPending() {
        stubAttempt(attempt());
        when(tasks.latestDispatch(MaterialTasks.EXTRACT_ROUTE, VERSION)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(1, VERSION + ":0", "PENDING", null)));

        assertFalse(recovery.recover(VERSION, NOW));

        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void redispatchesAConfirmedUnfinishedTaskOnlyAfterTheDelay() {
        stubAttempt(attempt());
        when(tasks.latestDispatch(MaterialTasks.EXTRACT_ROUTE, VERSION)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(2, VERSION + ":0", "CONFIRMED", NOW.minusSeconds(31))));

        assertTrue(recovery.recover(VERSION, NOW));

        verify(tasks).extraction(VERSION, 0, 3, NOW);
    }

    @Test
    void skipsARecentlyConfirmedTaskUntilTheDelayElapses() {
        stubAttempt(attempt());
        when(tasks.latestDispatch(MaterialTasks.EXTRACT_ROUTE, VERSION)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(2, VERSION + ":0", "CONFIRMED", NOW.minusSeconds(29))));

        assertFalse(recovery.recover(VERSION, NOW));

        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void recoversAnExpiredRunningClaimThroughTheDomainService() {
        MaterialExtractionEntity running = attempt();
        running.start(NOW.minusSeconds(121), "project2-material-text", "1");
        stubAttempt(running);
        when(service.recoverExpiredClaim(VERSION, 0, NOW, Duration.ofMillis(120_000))).thenReturn(true);

        assertTrue(recovery.recover(VERSION, NOW));

        verify(service).recoverExpiredClaim(VERSION, 0, NOW, Duration.ofMillis(120_000));
        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void leavesAnActiveRunningClaimAlone() {
        MaterialExtractionEntity running = attempt();
        running.start(NOW.minusSeconds(10), "project2-material-text", "1");
        stubAttempt(running);

        assertFalse(recovery.recover(VERSION, NOW));

        verify(service, never()).recoverExpiredClaim(any(), anyInt(), any(), any());
        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void schedulesAConfirmedFileThatHasNoExtractionRecord() {
        when(extractions.latest(VERSION)).thenReturn(Optional.empty());

        assertTrue(recovery.recover(VERSION, NOW));

        verify(service).schedule(version, file, fingerprint, NOW);
    }

    @Test
    void schedulesANewAttemptWhenTheConfirmedBindingChanged() {
        MaterialExtractionEntity stale = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                "old-fingerprint", 1, NOW);
        stubAttempt(stale);

        assertTrue(recovery.recover(VERSION, NOW));

        verify(service).schedule(version, file, fingerprint, NOW);
        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void ignoresWithdrawnVersionsAndUnconfirmedFiles() {
        version.withdraw("withdrawn", NOW);
        stubAttempt(attempt());

        assertFalse(recovery.recover(VERSION, NOW));

        verify(service, never()).schedule(any(), any(), any(), any());
        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void listsBoundedUniqueRecoveryCandidates() {
        UUID other = UUID.randomUUID();
        MaterialExtractionEntity first = attempt();
        MaterialExtractionEntity second = new MaterialExtractionEntity(UUID.randomUUID(), other, MATERIAL,
                fingerprint, 0, NOW);
        when(extractions.recoverable(NOW, NOW.minus(Duration.ofMillis(120_000)), 2))
                .thenReturn(List.of(first, second));
        when(files.extractionMissing(2)).thenReturn(List.of(VERSION, UUID.randomUUID()));

        List<UUID> candidates = recovery.candidates(NOW, 2);

        assertEquals(2, candidates.size());
        assertEquals(VERSION, candidates.getFirst());
        assertEquals(other, candidates.get(1));
    }

    private MaterialExtractionEntity stubAttempt(MaterialExtractionEntity attempt) {
        when(extractions.latest(VERSION)).thenReturn(Optional.of(attempt));
        when(extractions.attemptLocked(VERSION, attempt.attempt())).thenReturn(Optional.of(attempt));
        return attempt;
    }

    private MaterialExtractionEntity attempt() {
        return new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, fingerprint, 0, NOW);
    }

    private static MaterialFileEntity confirmedFile() {
        var result = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf", "application/pdf",
                10, NOW);
        result.confirm(OBJECT, 10, "checksum");
        return result;
    }

    private static MaterialVersionEntity version() {
        return new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", UUID.randomUUID(), NOW);
    }
}
