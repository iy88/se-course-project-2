package io.github.iy88.project2.material.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Extraction epoch fencing, staged PUT failure and derived-object cleanup intent. */
class MaterialExtractionsEpochTest {
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000201");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000202");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000203");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000204");
    private static final UUID EPOCH = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-22T06:00:00Z");
    private static final byte[] PDF = "%PDF-1.4 staged".getBytes(StandardCharsets.UTF_8);

    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final MaterialExtractionRepository extractions = mock(MaterialExtractionRepository.class);
    private final MaterialExtractionBlockRepository blocks = mock(MaterialExtractionBlockRepository.class);
    private final MaterialExtractionImageRepository images = mock(MaterialExtractionImageRepository.class);
    private final MaterialExtractionBlockImageRepository blockImages =
            mock(MaterialExtractionBlockImageRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialObjectStorage storage = mock(MaterialObjectStorage.class);
    private final MaterialTextExtractor textExtractor = mock(MaterialTextExtractor.class);
    private final MaterialImageExtractor imageExtractor = mock(MaterialImageExtractor.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    private final Map<UUID, MaterialObjectEntity> storedObjects = new HashMap<>();
    private MaterialExtractions service;

    @BeforeEach
    void setUp() throws Exception {
        when(runtime.lockCurrent()).thenReturn(
                Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "test")));
        service = new MaterialExtractions(extractions, blocks, images, blockImages, files, versions, objects,
                storage, textExtractor, imageExtractor, tasks,
                new MaterialExtractionLimits(32 * 1024, 64 * 1024,
                        List.of(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(120))), runtime);
        doAnswer(invocation -> {
            MaterialObjectEntity entity = invocation.getArgument(0);
            storedObjects.put(entity.id(), entity);
            return null;
        }).when(objects).persist(any());
        when(objects.find(any(), anyBoolean())).thenAnswer(invocation -> {
            UUID id = invocation.getArgument(0);
            if (OBJECT.equals(id)) {
                MaterialObjectEntity original = new MaterialObjectEntity(OBJECT, "material/original/epoch",
                        "application/pdf", NOW);
                original.confirm(PDF.length, MaterialExtractions.sha256("pdf"), "SHA-256", "application/pdf");
                return Optional.of(original);
            }
            return Optional.ofNullable(storedObjects.get(id));
        });
        doAnswer(invocation -> {
            Consumer<byte[]> consumer = invocation.getArgument(2);
            consumer.accept(PDF);
            return null;
        }).when(storage).read(anyString(), anyLong(), any());
        when(storage.allocateKey(any())).thenAnswer(invocation -> "material/derived/" + invocation.getArgument(0));
        when(textExtractor.extract(any(), any(), any())).thenReturn(new MaterialTextExtractor.Result("t", "1",
                List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", "page text"))));
        when(imageExtractor.extract(any(), any(), any())).thenReturn(
                new MaterialImageExtractor.Result(List.of(image("one"), image("two"))));
    }

    @Test
    void staleAttemptAfterNewerScheduledEpochOnlyEndsItsOwnRecord() throws Exception {
        MaterialFileEntity file = file();
        MaterialExtractionEntity old = attempt(file, 0, MaterialExtractions.fingerprint(file));
        MaterialExtractionEntity current = attempt(file, 1, MaterialExtractions.fingerprint(file));
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(old));
        when(extractions.latest(VERSION)).thenReturn(Optional.of(current));

        service.run(VERSION, 0, EPOCH, NOW);
        assertThat(old.status()).isEqualTo(MaterialExtractionState.FAILED);
        assertThat(old.failureReason()).contains("superseded");
        assertThat(current.status()).isEqualTo(MaterialExtractionState.WAITING);
        verify(files, never()).active(any(), anyBoolean());
        verify(storage, never()).read(anyString(), anyLong(), any());
        verify(blocks, never()).persist(any());
        verify(extractions, never()).persist(any());

        MaterialExtractionEntity running = attempt(file, 3, MaterialExtractions.fingerprint(file));
        running.start(NOW.minusSeconds(300), "project2-material-text", "1");
        when(extractions.attempt(VERSION, 3)).thenReturn(Optional.of(running));
        when(extractions.latest(VERSION)).thenReturn(Optional.of(current));
        assertThat(service.recoverExpiredClaim(VERSION, 3, NOW, Duration.ofSeconds(120))).isFalse();
        assertThat(running.status()).isEqualTo(MaterialExtractionState.FAILED);
        assertThat(running.failureReason()).contains("superseded");
        verify(extractions, never()).persist(any());
        verify(tasks, never()).extraction(any(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt(), any());
    }

    @Test
    void secondDerivedPutFailureWritesNoBlocksOrManifestAndKeepsCleanupRows() throws Exception {
        MaterialFileEntity file = file();
        MaterialExtractionEntity attempt = attempt(file, 0, MaterialExtractions.fingerprint(file));
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(extractions.latest(VERSION)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        List<Integer> puts = new ArrayList<>();
        doAnswer(invocation -> {
            puts.add(1);
            if (puts.size() == 2) {
                throw new IOException("second image put failed");
            }
            return null;
        }).when(storage).put(anyString(), anyString(), any());

        service.run(VERSION, 0, EPOCH, NOW);

        assertThat(puts).hasSize(2);
        assertThat(attempt.status()).isNotEqualTo(MaterialExtractionState.READY);
        verify(blocks, never()).persist(any());
        verify(blocks, never()).deleteByExtraction(any());
        verify(images, never()).persist(any());
        verify(blockImages, never()).persist(any());
        assertThat(storedObjects.values()).hasSize(2).allSatisfy(object ->
                assertThat(object.objectStatus()).isEqualTo("STAGED"));
        assertThat(storedObjects.values().stream().filter(MaterialObjectEntity::derivedPutPending)).hasSize(1);
        verify(tasks, times(2)).cleanup(any(), anyString(), any(Instant.class));
        verify(storage, times(2)).delete(anyString());
    }

    @Test
    void replacementDeletesManifestAndRegistersCleanupForDerivedObjectsOnly() {
        MaterialExtractionEntity extraction = attempt(file(), 0, "fingerprint");
        MaterialExtractionImageEntity derived = new MaterialExtractionImageEntity(UUID.randomUUID(), extraction.id(),
                0, FILE, OBJECT, UUID.randomUUID(), "PAGE", "p=1", 1, "DERIVED", "image/png", "checksum");
        MaterialExtractionImageEntity original = new MaterialExtractionImageEntity(UUID.randomUUID(), extraction.id(),
                0, FILE, OBJECT, OBJECT, "FILE_NAME", "file=notes.pdf", 1, "ORIGINAL", "image/png", "checksum");
        MaterialObjectEntity derivedObject = new MaterialObjectEntity(derived.derivedObjectId(),
                "material/derived/derived", "image/png", NOW);
        derivedObject.confirm(10, "checksum", "SHA-256", "image/png");
        when(extractions.byVersion(VERSION)).thenReturn(List.of(extraction));
        when(images.byExtraction(extraction.id())).thenReturn(List.of(derived, original));
        when(objects.find(derived.derivedObjectId(), true)).thenReturn(Optional.of(derivedObject));

        service.discardForReplacement(VERSION);

        verify(blockImages).deleteByExtraction(extraction.id());
        verify(blocks).deleteByExtraction(extraction.id());
        verify(images).deleteByExtraction(extraction.id());
        assertThat(derivedObject.objectStatus()).isEqualTo("CLEANUP_PENDING");
        verify(tasks).cleanup(org.mockito.ArgumentMatchers.eq(derived.derivedObjectId()),
                org.mockito.ArgumentMatchers.eq("material/derived/derived"), any(Instant.class));
        verify(objects, never()).find(OBJECT, true);
    }

    private static MaterialImageExtractor.ExtractedImage image(String name) {
        byte[] content = ("png-" + name).getBytes(StandardCharsets.UTF_8);
        return new MaterialImageExtractor.ExtractedImage("PAGE", "p=1", 1, "image/png", content,
                MaterialExtractions.sha256(name));
    }

    private static MaterialFileEntity file() {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", PDF.length, NOW);
        file.confirm(OBJECT, PDF.length, MaterialExtractions.sha256("pdf"));
        return file;
    }

    private static MaterialExtractionEntity attempt(MaterialFileEntity file, int attempt, String fingerprint) {
        return new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, fingerprint, attempt, NOW);
    }

    private static MaterialVersionEntity version() {
        return new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", UUID.randomUUID(), NOW);
    }
}
