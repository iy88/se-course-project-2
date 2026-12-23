package io.github.iy88.project2.material;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.extraction.MaterialImageExtractor;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import io.github.iy88.project2.material.extraction.PermanentExtractionException;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Extraction attempt state machine: success, permanent failure, transient retry and stale tasks. */
class MaterialExtractionsTest {
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID EPOCH = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final byte[] PDF_CONTENT = "%PDF-1.4".getBytes(StandardCharsets.UTF_8);
    private static final List<Duration> RETRY_DELAYS = List.of(Duration.ofSeconds(5), Duration.ofSeconds(30),
            Duration.ofSeconds(120));

    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final MaterialExtractionRepository extractions = mock(MaterialExtractionRepository.class);
    private final MaterialExtractionBlockRepository blocks = mock(MaterialExtractionBlockRepository.class);
    private final MaterialExtractionImageRepository images = mock(MaterialExtractionImageRepository.class);
    private final MaterialExtractionBlockImageRepository blockImages =
            mock(MaterialExtractionBlockImageRepository.class);
    private final MaterialImageExtractor imageExtractor = mock(MaterialImageExtractor.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialObjectStorage storage = mock(MaterialObjectStorage.class);
    private final MaterialTextExtractor extractor = mock(MaterialTextExtractor.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    private MaterialExtractions service;

    @BeforeEach
    void setup() {
        when(runtime.lockCurrent()).thenReturn(
                Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "test")));
        service = service(limits(RETRY_DELAYS));
    }

    @Test
    void aReadyAttemptFreezesBlocksAndMarksTheFileReady() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        readContent();
        when(extractor.extract(eq("notes.pdf"), eq("application/pdf"), any())).thenReturn(
                new MaterialTextExtractor.Result("project2-material-text", "1",
                        List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", "hello"))));

        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.READY, attempt.status());
        assertEquals(1, attempt.blockCount());
        assertEquals(MaterialExtractionState.READY, file.extractionState());
        verify(blocks).persist(any(MaterialExtractionBlockEntity.class));
    }

    @Test
    void aPermanentFailureMarksTheAttemptAndFileFailedWithoutRetry() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        readContent();
        when(extractor.extract(any(), any(), any())).thenThrow(
                new PermanentExtractionException("Unsupported material format."));

        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.FAILED, attempt.status());
        assertEquals(MaterialExtractionState.FAILED, file.extractionState());
        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void aTransientFailureSchedulesOneDelayedRetry() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        readContent();
        when(extractor.extract(any(), any(), any())).thenThrow(new IllegalStateException("disk hiccup"));
        when(extractions.byVersion(VERSION)).thenReturn(List.of(attempt));

        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.WAITING, file.extractionState());
        org.mockito.ArgumentCaptor<MaterialExtractionEntity> next =
                org.mockito.ArgumentCaptor.forClass(MaterialExtractionEntity.class);
        verify(extractions).persist(next.capture());
        assertEquals(NOW.plusSeconds(5), next.getValue().nextAttemptAt());
        verify(tasks).extraction(eq(VERSION), eq(1), eq(2), eq(NOW.plusSeconds(5)));
    }

    @Test
    void anExpiredClaimEndsTheOldAttemptAndSchedulesTheBoundedRetry() {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        attempt.start(NOW.minusSeconds(121), "project2-material-text", "1");
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(extractions.byVersion(VERSION)).thenReturn(List.of(attempt));

        assertTrue(service.recoverExpiredClaim(VERSION, 0, NOW, Duration.ofSeconds(120)));

        assertEquals(MaterialExtractionState.FAILED, attempt.status());
        org.mockito.ArgumentCaptor<MaterialExtractionEntity> next =
                org.mockito.ArgumentCaptor.forClass(MaterialExtractionEntity.class);
        verify(extractions).persist(next.capture());
        assertEquals(NOW.plusSeconds(5), next.getValue().nextAttemptAt());
        verify(tasks).extraction(eq(VERSION), eq(1), eq(2), eq(NOW.plusSeconds(5)));
    }

    @Test
    void anActiveClaimIsNotExpired() {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        attempt.start(NOW.minusSeconds(10), "project2-material-text", "1");
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));

        assertFalse(service.recoverExpiredClaim(VERSION, 0, NOW, Duration.ofSeconds(120)));

        assertEquals(MaterialExtractionState.RUNNING, attempt.status());
        verify(extractions, never()).persist(any(MaterialExtractionEntity.class));
        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void aWithdrawnVersionIsNotExtractedByTheWorker() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        MaterialVersionEntity version = version();
        version.withdraw("withdrawn", NOW);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));

        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.WAITING, attempt.status());
        verify(storage, never()).read(any(), anyLong(), any());
    }

    @Test
    void duplicateDeliveryAfterReadyDoesNotReadOrExtractAgain() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        readContent();
        when(extractor.extract(eq("notes.pdf"), eq("application/pdf"), any())).thenReturn(
                new MaterialTextExtractor.Result("project2-material-text", "1",
                        List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", "hello"))));

        service.run(VERSION, 0, EPOCH, NOW);
        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.READY, attempt.status());
        verify(storage).read(eq("project2/dev/material/original/object"), eq((long) PDF_CONTENT.length), any());
        verify(extractor).extract(eq("notes.pdf"), eq("application/pdf"), any());
    }

    @Test
    void aStaleTaskDoesNotTouchTheCurrentBinding() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                "another-fingerprint", 0, NOW);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));

        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.WAITING, attempt.status());
        verify(blocks, never()).persist(any());
        verify(storage, never()).read(any(), anyLong(), any());
    }

    @Test
    void aReadyAttemptForAReplacedFileIsNotProjectedAsCurrent() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        attempt.ready(1, 5, "hash", NOW);
        MaterialFileEntity replacement = new MaterialFileEntity(UUID.randomUUID(), VERSION, UUID.randomUUID(),
                "notes-v2.pdf", "application/pdf", PDF_CONTENT.length, NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(attempt));
        when(files.active(VERSION, false)).thenReturn(Optional.of(replacement));

        MaterialViews.Extraction view = service.view(VERSION);

        assertEquals(MaterialExtractionState.WAITING, view.status());
        assertTrue(view.blocks().isEmpty());
        verify(blocks, never()).byExtraction(any());
    }

    @Test
    void replacementDeletesBlocksOfEveryEarlierAttempt() {
        MaterialExtractionEntity first = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, "f1", 0,
                NOW);
        MaterialExtractionEntity second = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, "f2", 1,
                NOW);
        when(extractions.byVersion(VERSION)).thenReturn(List.of(first, second));

        service.discardForReplacement(VERSION);

        verify(blocks).deleteByExtraction(first.id());
        verify(blocks).deleteByExtraction(second.id());
    }

    @Test
    void extractionKeepsTheCompleteSourceBlockText() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        String longText = "x".repeat(10_000);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        readContent();
        when(extractor.extract(any(), any(), any())).thenReturn(new MaterialTextExtractor.Result(
                "project2-material-text", "1", List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", longText))));

        service.run(VERSION, 0, EPOCH, NOW);

        org.mockito.ArgumentCaptor<MaterialExtractionBlockEntity> block =
                org.mockito.ArgumentCaptor.forClass(MaterialExtractionBlockEntity.class);
        verify(blocks).persist(block.capture());
        assertEquals(longText, block.getValue().text());
        assertEquals(10_000, attempt.charCount());
    }

    @Test
    void schedulingCreatesTheNextAttemptAndItsTask() {
        MaterialVersionEntity version = version();
        MaterialFileEntity file = confirmedFile();
        when(extractions.latest(VERSION)).thenReturn(Optional.empty());

        var created = service.schedule(version, file, "fp", NOW);

        assertEquals(0, created.attempt());
        assertEquals(NOW, created.nextAttemptAt());
        verify(extractions).persist(any(MaterialExtractionEntity.class));
        verify(tasks).extraction(VERSION, 0, 1, NOW);
    }

    @Test
    void retryingARunningAttemptIsRejected() {
        MaterialVersionEntity version = version();
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity running = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, "fp", 0,
                NOW);
        running.start(NOW, "project2-material-text", "1");
        when(versions.require(VERSION, true)).thenReturn(version);
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(extractions.latest(VERSION)).thenReturn(Optional.of(running));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.retry(VERSION, null, NOW));
        assertEquals("EXTRACTION_NOT_RETRYABLE", failure.code());
    }

    @Test
    void aReplacementOriginalStartsItsOwnFiveThirtyOneTwentyRetryBudget() throws Exception {
        MaterialFileEntity replacement = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes-v2.pdf",
                "application/pdf", PDF_CONTENT.length, NOW);
        UUID replacementObject = UUID.randomUUID();
        replacement.confirm(replacementObject, PDF_CONTENT.length, "checksum-v2");
        String replacementFingerprint = MaterialExtractions.fingerprint(replacement);
        List<MaterialExtractionEntity> history = new java.util.ArrayList<>();
        for (int oldAttempt = 0; oldAttempt < 4; oldAttempt++) {
            history.add(new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, "old-original", oldAttempt,
                    NOW));
        }
        when(extractions.byVersion(VERSION)).thenAnswer(invocation -> List.copyOf(history));
        org.mockito.Mockito.doAnswer(invocation -> {
            history.add(invocation.getArgument(0));
            return null;
        }).when(extractions).persist(any(MaterialExtractionEntity.class));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(replacement));
        when(objects.find(replacementObject, false)).thenReturn(Optional.of(
                new MaterialObjectEntity(replacementObject, "project2/dev/material/original/replacement",
                        "application/pdf", NOW)));
        readContent();
        when(extractor.extract(any(), any(), any())).thenThrow(new IllegalStateException("transient disk"));

        long[] delays = {5, 30, 120};
        for (int index = 0; index < 4; index++) {
            int attemptNo = 4 + index;
            MaterialExtractionEntity attempt;
            if (index == 0) {
                attempt = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, replacementFingerprint,
                        attemptNo, NOW);
                history.add(attempt);
            } else {
                attempt = history.getLast();
                assertEquals(attemptNo, attempt.attempt());
            }
            when(extractions.attempt(VERSION, attemptNo)).thenReturn(Optional.of(attempt));

            service.run(VERSION, attemptNo, EPOCH, NOW);

            if (index < 3) {
                assertEquals(MaterialExtractionState.WAITING, replacement.extractionState());
                verify(tasks).extraction(eq(VERSION), eq(attemptNo + 1), eq(attemptNo + 2),
                        eq(NOW.plusSeconds(delays[index])));
            } else {
                assertEquals(MaterialExtractionState.FAILED, replacement.extractionState());
                assertEquals(MaterialExtractionState.FAILED, attempt.status());
            }
        }
        verify(tasks, org.mockito.Mockito.times(3)).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void readsTheEntireConfirmedOriginal() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        readContent();
        when(extractor.extract(eq("notes.pdf"), eq("application/pdf"), any())).thenReturn(
                new MaterialTextExtractor.Result("project2-material-text", "1",
                        List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", "hello"))));
        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.READY, attempt.status());
        verify(storage).read(eq("project2/dev/material/original/object"), eq((long) PDF_CONTENT.length), any());
    }

    @Test
    void aReadLengthThatDiffersFromTheConfirmedSizeIsRejectedWithoutParsing() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        doAnswer(invocation -> {
            Consumer<byte[]> consumer = invocation.getArgument(2);
            consumer.accept("%PDF-1.4\n".getBytes(StandardCharsets.UTF_8));
            return null;
        }).when(storage).read(any(), anyLong(), any());

        service.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.FAILED, attempt.status());
        assertEquals("The original object size does not match the confirmed size.", attempt.failureReason());
        assertEquals(MaterialExtractionState.FAILED, file.extractionState());
        verify(extractor, never()).extract(any(), any(), any());
        verify(tasks, never()).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void customRetryDelaysControlBackoffAndRetryCount() throws Exception {
        MaterialFileEntity file = confirmedFile();
        MaterialExtractionEntity attempt = waitingAttempt(file);
        List<MaterialExtractionEntity> history = new java.util.ArrayList<>();
        history.add(attempt);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(extractions.byVersion(VERSION)).thenAnswer(invocation -> List.copyOf(history));
        org.mockito.Mockito.doAnswer(invocation -> {
            history.add(invocation.getArgument(0));
            return null;
        }).when(extractions).persist(any(MaterialExtractionEntity.class));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(object()));
        doThrow(new IOException("storage hiccup")).when(storage).read(any(), anyLong(), any());
        MaterialExtractions configured = service(limits(List.of(Duration.ofSeconds(7))));

        configured.run(VERSION, 0, EPOCH, NOW);

        assertEquals(MaterialExtractionState.WAITING, file.extractionState());
        verify(tasks).extraction(eq(VERSION), eq(1), eq(2), eq(NOW.plusSeconds(7)));
        verify(extractor, never()).extract(any(), any(), any());
        MaterialExtractionEntity retry = history.getLast();
        when(extractions.attempt(VERSION, 1)).thenReturn(Optional.of(retry));

        configured.run(VERSION, 1, EPOCH, NOW);

        assertEquals(MaterialExtractionState.FAILED, retry.status());
        assertEquals(MaterialExtractionState.FAILED, file.extractionState());
        verify(tasks, org.mockito.Mockito.times(1)).extraction(any(), anyInt(), anyInt(), any());
    }

    @Test
    void extractionLimitsValidateConfigurationAndRetrySchedule() {
        var configuration = new MaterialConfiguration();
        assertThrows(IllegalArgumentException.class,
                () -> configuration.materialExtractionLimits(100, 99, 256, "5,30,120"));
        assertThrows(IllegalArgumentException.class,
                () -> configuration.materialExtractionLimits(100, 100, 99, "5,30,120"));
        assertEquals(100L, configuration.materialExtractionLimits(100, 100, 100, "").zipTotalMaxBytes());

        assertThrows(IllegalArgumentException.class, () -> new MaterialExtractionLimits(0, 64, RETRY_DELAYS));
        assertThrows(IllegalArgumentException.class, () -> new MaterialExtractionLimits(64, 32, RETRY_DELAYS));
        assertThrows(IllegalArgumentException.class, () -> new MaterialExtractionLimits(-1, 64, RETRY_DELAYS));
        assertThrows(IllegalArgumentException.class, () -> new MaterialExtractionLimits(32, -1, RETRY_DELAYS));
        assertThrows(IllegalArgumentException.class, () -> new MaterialExtractionLimits(10, 64, List.of(Duration.ZERO)));
        assertThrows(IllegalArgumentException.class,
                () -> new MaterialExtractionLimits(10, 64, List.of(Duration.ofSeconds(-5))));

        assertEquals(List.<Duration>of(), MaterialExtractionLimits.parseRetryDelays(""));
        assertEquals(List.<Duration>of(), MaterialExtractionLimits.parseRetryDelays("   "));
        assertEquals(List.of(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(120)),
                MaterialExtractionLimits.parseRetryDelays("5,30,120"));
        assertEquals(List.of(Duration.ofSeconds(7), Duration.ofSeconds(15)),
                MaterialExtractionLimits.parseRetryDelays(" 7 , 15 "));
        assertThrows(IllegalArgumentException.class, () -> MaterialExtractionLimits.parseRetryDelays("5,x"));
        assertThrows(IllegalArgumentException.class, () -> MaterialExtractionLimits.parseRetryDelays("5,,30"));
    }

    private MaterialExtractions service(MaterialExtractionLimits limits) {
        return new MaterialExtractions(extractions, blocks, images, blockImages, files, versions, objects,
                storage, extractor, imageExtractor, tasks, limits, runtime);
    }

    private static MaterialExtractionLimits limits(List<Duration> retryDelays) {
        return new MaterialExtractionLimits(32 * 1024, 64 * 1024, retryDelays);
    }

    private void readContent() throws Exception {
        doAnswer(invocation -> {
            Consumer<byte[]> consumer = invocation.getArgument(2);
            consumer.accept(PDF_CONTENT);
            return null;
        }).when(storage).read(any(), anyLong(), any());
    }

    private static MaterialExtractionEntity waitingAttempt(MaterialFileEntity file) {
        return new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                MaterialExtractions.fingerprint(file), 0, NOW);
    }

    private static MaterialFileEntity confirmedFile() {
        return confirmedFile(PDF_CONTENT.length);
    }

    private static MaterialFileEntity confirmedFile(long sizeBytes) {
        var file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf", "application/pdf",
                sizeBytes, NOW);
        file.confirm(OBJECT, sizeBytes, "checksum");
        return file;
    }

    private static MaterialObjectEntity object() {
        return new MaterialObjectEntity(OBJECT, "project2/dev/material/original/object", "application/pdf", NOW);
    }

    private static MaterialVersionEntity version() {
        return new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", UUID.randomUUID(), NOW);
    }
}
