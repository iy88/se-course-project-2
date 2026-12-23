package io.github.iy88.project2.material;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.extraction.MaterialImageExtractor;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Derived image staging order, partial PUT failure and durable cleanup intent checks. */
class MaterialDerivedImagesUnitTest {
    private static final UUID MATERIAL = UUID.randomUUID();
    private static final UUID VERSION = UUID.randomUUID();
    private static final UUID FILE = UUID.randomUUID();
    private static final UUID OBJECT = UUID.randomUUID();
    private static final UUID EPOCH = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-22T06:00:00Z");
    private static final byte[] CONTENT = "%PDF-test".getBytes(java.nio.charset.StandardCharsets.UTF_8);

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
    private final Map<UUID, MaterialObjectEntity> objectStore = new HashMap<>();
    private MaterialObjectEntity originalObject;

    @BeforeEach
    void setup() throws IOException {
        when(runtime.lockCurrent()).thenReturn(
                Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "test")));
        originalObject = new MaterialObjectEntity(OBJECT, "material/original/unit-test", "application/pdf", NOW);
        originalObject.confirm(CONTENT.length, "orig-checksum", "SHA-256", "application/pdf");
        doAnswer(call -> {
            MaterialObjectEntity entity = call.getArgument(0);
            objectStore.put(entity.id(), entity);
            return null;
        }).when(objects).persist(any());
        when(objects.find(any(), anyBoolean())).thenAnswer(call -> {
            UUID id = call.getArgument(0);
            if (id.equals(OBJECT)) {
                return Optional.of(originalObject);
            }
            return Optional.ofNullable(objectStore.get(id));
        });
        doAnswer(call -> {
            Consumer<byte[]> consumer = call.getArgument(2);
            consumer.accept(CONTENT);
            return null;
        }).when(storage).read(anyString(), anyLong(), any());
    }

    @Test
    void allPutsFinishBeforeAnyConfirmOrImageManifestWrite() throws IOException {
        List<MaterialImageExtractor.ExtractedImage> two = List.of(image("one"), image("two"));
        when(imageExtractor.extract(any(), any(), any()))
                .thenReturn(new MaterialImageExtractor.Result(two));
        MaterialFileEntity file = file();
        MaterialExtractionEntity attempt = attempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(extractor.extract(any(), any(), any())).thenReturn(
                new MaterialTextExtractor.Result("t", "1",
                        List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", "text"))));
        when(storage.allocateKey(any())).thenAnswer(call -> "derived/" + call.getArgument(0));

        MaterialExtractions service = new MaterialExtractions(extractions, blocks, images, blockImages, files,
                versions, objects, storage, extractor, imageExtractor, tasks,
                new MaterialExtractionLimits(32 * 1024, 64 * 1024, List.of(Duration.ofSeconds(5))),
                runtime, transactionManager(), Clock.fixed(NOW, ZoneOffset.UTC), 120_000);
        service.run(VERSION, 0, EPOCH, NOW);

        verify(storage, times(2)).put(anyString(), anyString(), any());
        verify(tasks, times(2)).cleanup(any(), anyString(), any(Instant.class));
        ArgumentCaptor<MaterialExtractionImageEntity> captor =
                ArgumentCaptor.forClass(MaterialExtractionImageEntity.class);
        verify(images, times(2)).persist(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(image -> {
            assertThat(image.kind()).isEqualTo("DERIVED");
            assertThat(objectStore.get(image.derivedObjectId()).objectStatus()).isEqualTo("CONFIRMED");
        });
        assertThat(attempt.status()).isEqualTo(MaterialExtractionState.READY);
    }

    @Test
    void secondPutFailureWritesNoManifestAndCleansUploadedDerivedBytes() throws IOException {
        when(imageExtractor.extract(any(), any(), any())).thenReturn(
                new MaterialImageExtractor.Result(List.of(image("one"), image("two"))));
        MaterialFileEntity file = file();
        MaterialExtractionEntity attempt = attempt(file);
        when(extractions.attempt(VERSION, 0)).thenReturn(Optional.of(attempt));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(extractor.extract(any(), any(), any())).thenReturn(
                new MaterialTextExtractor.Result("t", "1",
                        List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", "text"))));
        when(storage.allocateKey(any())).thenAnswer(call -> "derived/" + call.getArgument(0));

        List<String> order = new ArrayList<>();
        doAnswer(call -> {
            String key = call.getArgument(0);
            order.add("put:" + key);
            if (key.endsWith(objectKeySuffix(1))) {
                throw new IOException("second image put failed");
            }
            return null;
        }).when(storage).put(anyString(), anyString(), any());
        doAnswer(call -> {
            order.add("delete:" + call.getArgument(0));
            return null;
        }).when(storage).delete(anyString());

        MaterialExtractions service = new MaterialExtractions(extractions, blocks, images, blockImages, files,
                versions, objects, storage, extractor, imageExtractor, tasks,
                new MaterialExtractionLimits(32 * 1024, 64 * 1024, List.of(Duration.ofSeconds(5))),
                runtime, transactionManager(), Clock.fixed(NOW, ZoneOffset.UTC), 120_000);
        service.run(VERSION, 0, EPOCH, NOW);

        verify(images, never()).persist(any());
        assertThat(attempt.status()).isNotEqualTo(MaterialExtractionState.READY);
        assertThat(objectStore.values()).hasSize(2)
                .allSatisfy(object -> assertThat(object.objectStatus()).isEqualTo("STAGED"));
        assertThat(order).anyMatch(entry -> entry.startsWith("delete:"));
        verify(tasks, times(2)).cleanup(any(), anyString(), any(Instant.class));
        verify(storage, atLeastOnce()).delete(anyString());
    }

    private static org.springframework.transaction.PlatformTransactionManager transactionManager() {
        var manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(
                new org.springframework.transaction.support.SimpleTransactionStatus());
        return manager;
    }

    private String objectKeySuffix(int index) {
        List<UUID> ids = new ArrayList<>(objectStore.keySet());
        ids.sort(UUID::compareTo);
        if (index >= ids.size()) {
            return "";
        }
        return ids.get(index).toString();
    }

    private static MaterialImageExtractor.ExtractedImage image(String name) {
        return new MaterialImageExtractor.ExtractedImage("PAGE", "p=1", 1, "image/png",
                name.getBytes(java.nio.charset.StandardCharsets.UTF_8), MaterialExtractions.sha256(name));
    }

    private static MaterialFileEntity file() {
        var file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf", "application/pdf",
                CONTENT.length, NOW);
        file.confirm(OBJECT, CONTENT.length, "checksum");
        return file;
    }

    private static MaterialExtractionEntity attempt(MaterialFileEntity file) {
        return new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                MaterialExtractions.fingerprint(file), 0, NOW);
    }

    private static MaterialVersionEntity version() {
        return new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", UUID.randomUUID(), NOW);
    }
}
