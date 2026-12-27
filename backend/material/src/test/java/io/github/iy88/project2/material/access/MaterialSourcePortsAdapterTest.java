package io.github.iy88.project2.material.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockImageEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Frozen source reads: version/file/attempt/block isolation, exact images and citation errors. */
class MaterialSourcePortsAdapterTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000101");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000102");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000103");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000104");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000105");
    private static final UUID EXTRACTION = UUID.fromString("00000000-0000-4000-8000-000000000106");
    private static final UUID DERIVED_OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000107");
    private static final UUID IMAGE_ROW = UUID.fromString("00000000-0000-4000-8000-000000000108");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000109");
    private static final UUID CONTENT = UUID.fromString("00000000-0000-4000-8000-00000000010a");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-00000000010b");
    private static final UUID VISIT = UUID.fromString("00000000-0000-4000-8000-00000000010c");
    private static final Instant NOW = Instant.parse("2026-12-22T06:00:00Z");
    private static final byte[] DERIVED_BYTES = "png-derived".getBytes(StandardCharsets.UTF_8);

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialExtractionRepository extractions = mock(MaterialExtractionRepository.class);
    private final MaterialExtractionBlockRepository blocks = mock(MaterialExtractionBlockRepository.class);
    private final MaterialExtractionImageRepository images = mock(MaterialExtractionImageRepository.class);
    private final MaterialExtractionBlockImageRepository blockImages =
            mock(MaterialExtractionBlockImageRepository.class);
    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialObjectStorage storage = mock(MaterialObjectStorage.class);
    private final MaterialAccess access = mock(MaterialAccess.class);
    private final CoursePorts courses = mock(CoursePorts.class);
    private MaterialSourcePortsAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new MaterialSourcePortsAdapter(materials, versions, files, extractions, blocks, images,
                blockImages, objects, storage, access, courses);
        when(materials.find(MATERIAL, false))
                .thenReturn(Optional.of(new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW)));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(availableVersion()));
        when(versions.sourceStates(List.of(VERSION))).thenReturn(List.of(
                new MaterialVersionRepository.SourceState(VERSION, MATERIAL, MaterialVersionStatus.AVAILABLE, OBJECT)));
        when(courses.publiclyBoundMaterials(Set.of(MATERIAL))).thenReturn(Set.of(MATERIAL));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
        when(files.find(FILE, false)).thenReturn(Optional.of(file()));
        when(courses.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(),
                List.of(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL)),
                List.of(), List.of()));
    }

    @Test
    void locksHistoryAndCurrentEvidenceInOneDatabaseOrderedBatchBeforeVersions() {
        UUID current = UUID.fromString("f0000000-0000-4000-8000-000000000102");
        adapter.lockSources(List.of(VERSION, VERSION), List.of(current, MATERIAL));

        var order = inOrder(materials, versions);
        order.verify(materials).lockSourceParents(Set.of(VERSION), List.of(current, MATERIAL));
        order.verify(versions).lockHistoryForRead(Set.of(VERSION));
        verify(materials, never()).lockByIds(any());
        verify(materials, never()).find(any(), org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void openabilityDistinguishesKnownIneligibleStatesAndPropagatesUnknownStoreFailures() {
        assertThat(adapter.isOpenable(VERSION)).isEqualTo(new MaterialSourcePorts.Openable(true, null));

        var old = UUID.randomUUID();
        var draft = UUID.randomUUID();
        var missing = UUID.randomUUID();
        var noObject = UUID.randomUUID();
        var ids = List.of(VERSION, old, draft, missing, noObject);
        when(versions.sourceStates(ids)).thenReturn(List.of(
                new MaterialVersionRepository.SourceState(VERSION, MATERIAL, MaterialVersionStatus.OFF_SHELF, OBJECT),
                new MaterialVersionRepository.SourceState(old, MATERIAL, MaterialVersionStatus.SUPERSEDED, OBJECT),
                new MaterialVersionRepository.SourceState(draft, MATERIAL, MaterialVersionStatus.PENDING_REVIEW, OBJECT),
                new MaterialVersionRepository.SourceState(noObject, MATERIAL, MaterialVersionStatus.AVAILABLE, null)));
        var result = adapter.openability(ids);
        assertThat(result.get(VERSION).reasonCode()).isEqualTo("MATERIAL_OFF_SHELF");
        assertThat(result.get(old).reasonCode()).isEqualTo("MATERIAL_VERSION_SUPERSEDED");
        assertThat(result.get(draft).reasonCode()).isEqualTo("MATERIAL_NOT_PUBLIC");
        assertThat(result.get(missing).reasonCode()).isEqualTo("MATERIAL_NOT_FOUND");
        assertThat(result.get(noObject).reasonCode()).isEqualTo("MATERIAL_NOT_PUBLIC");
        when(courses.publiclyBoundMaterials(Set.of(MATERIAL))).thenReturn(Set.of());
        assertThat(adapter.isOpenable(VERSION).reasonCode()).isEqualTo("MATERIAL_NOT_PUBLIC");
        when(courses.publiclyBoundMaterials(Set.of(MATERIAL))).thenThrow(new IllegalStateException("course store down"));
        assertThatThrownBy(() -> adapter.isOpenable(VERSION)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void frozenBlocksAndImageRelationsRejectOtherFilesAndAttemptEpochs() throws Exception {
        MaterialExtractionEntity extraction = readyExtraction(2);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(extraction));
        MaterialExtractionBlockEntity block = new MaterialExtractionBlockEntity(EXTRACTION, 1, "PAGE", "p=3",
                FILE, OBJECT, "page three");
        setBlockId(block, 41L);
        when(blocks.byExtraction(EXTRACTION)).thenReturn(List.of(block));
        MaterialExtractionImageEntity image = new MaterialExtractionImageEntity(IMAGE_ROW, EXTRACTION, 2, FILE,
                OBJECT, DERIVED_OBJECT, "PAGE", "p=3", 1, "DERIVED", "image/png", "checksum-image");
        when(images.byExtraction(EXTRACTION)).thenReturn(List.of(image));
        MaterialExtractionBlockImageEntity matching = new MaterialExtractionBlockImageEntity(UUID.randomUUID(),
                EXTRACTION, 41L, IMAGE_ROW, FILE, 2, "LOCATION", 1);
        MaterialExtractionBlockImageEntity oldEpoch = new MaterialExtractionBlockImageEntity(UUID.randomUUID(),
                EXTRACTION, 41L, IMAGE_ROW, FILE, 1, "CAPTION", 2);
        MaterialExtractionBlockImageEntity otherFile = new MaterialExtractionBlockImageEntity(UUID.randomUUID(),
                EXTRACTION, 41L, IMAGE_ROW, UUID.randomUUID(), 2, "CAPTION", 3);
        when(blockImages.byExtraction(EXTRACTION)).thenReturn(List.of(oldEpoch, otherFile, matching));
        when(objects.find(DERIVED_OBJECT, false)).thenReturn(Optional.of(confirmedObject(DERIVED_OBJECT,
                DERIVED_BYTES.length, "checksum-image", "image/png")));

        MaterialSourcePorts.FrozenBlocks frozen = adapter.readActiveBlocks(VERSION);

        assertThat(frozen.extractionAttempt()).isEqualTo(2);
        assertThat(frozen.blocks()).hasSize(1);
        assertThat(frozen.blocks().getFirst().fileId()).isEqualTo(FILE);
        assertThat(frozen.blocks().getFirst().objectId()).isEqualTo(OBJECT);
        assertThat(frozen.blocks().getFirst().imageRefs()).singleElement().satisfies(ref -> {
            assertThat(ref.objectId()).isEqualTo(DERIVED_OBJECT);
            assertThat(ref.relationType()).isEqualTo("LOCATION");
            assertThat(ref.unitRef()).isEqualTo("p=3");
        });
    }

    @Test
    void activeBlocksRejectExtractionSourceMismatchAndForeignBlockFile() {
        MaterialExtractionEntity extraction = readyExtraction(2);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(extraction));
        MaterialExtractionEntity mismatch = new MaterialExtractionEntity(EXTRACTION, VERSION, MATERIAL,
                MaterialExtractions.fingerprint(FILE, UUID.randomUUID()), 2, NOW);
        mismatch.ready(1, 5, "hash", NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(mismatch));
        assertThatThrownBy(() -> adapter.readActiveBlocks(VERSION))
                .isInstanceOfSatisfying(MaterialFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("EXTRACTION_SOURCE_MISMATCH"));

        when(extractions.latest(VERSION)).thenReturn(Optional.of(extraction));
        MaterialExtractionBlockEntity foreign = new MaterialExtractionBlockEntity(EXTRACTION, 1, "PAGE", "p=3",
                UUID.randomUUID(), OBJECT, "wrong file");
        when(blocks.byExtraction(EXTRACTION)).thenReturn(List.of(foreign));
        assertThatThrownBy(() -> adapter.readActiveBlocks(VERSION))
                .isInstanceOfSatisfying(MaterialFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("EXTRACTION_SOURCE_MISMATCH"));
    }

    @Test
    void evidenceImagesAreScopedToExactVersionFileAndAttemptAndSamePageStaysIsolated() {
        MaterialExtractionEntity extraction = readyExtraction(2);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(extraction));
        UUID otherFile = UUID.fromString("00000000-0000-4000-8000-00000000010d");
        UUID otherObject = UUID.fromString("00000000-0000-4000-8000-00000000010e");
        MaterialExtractionImageEntity matching = new MaterialExtractionImageEntity(IMAGE_ROW, EXTRACTION, 2, FILE,
                OBJECT, DERIVED_OBJECT, "PAGE", "p=3", 1, "DERIVED", "image/png", "checksum-image");
        MaterialExtractionImageEntity wrongAttempt = new MaterialExtractionImageEntity(UUID.randomUUID(), EXTRACTION,
                1, FILE, OBJECT, UUID.randomUUID(), "PAGE", "p=3", 2, "DERIVED", "image/png", "old-checksum");
        MaterialExtractionImageEntity wrongFile = new MaterialExtractionImageEntity(UUID.randomUUID(), EXTRACTION,
                2, otherFile, OBJECT, otherObject, "PAGE", "p=3", 3, "DERIVED", "image/png", "other-checksum");
        when(images.byExtractionAndFileAndRef(EXTRACTION, FILE, "p=3"))
                .thenReturn(List.of(matching, wrongAttempt, wrongFile));
        when(objects.find(DERIVED_OBJECT, false)).thenReturn(Optional.of(confirmedObject(DERIVED_OBJECT,
                DERIVED_BYTES.length, "checksum-image", "image/png")));

        List<MaterialSourcePorts.EvidenceImage> found = adapter.evidenceImages(VERSION, FILE, "p=3");

        assertThat(found).singleElement().satisfies(image -> {
            assertThat(image.imageId()).isEqualTo(IMAGE_ROW);
            assertThat(image.objectId()).isEqualTo(DERIVED_OBJECT);
            assertThat(image.materialVersionId()).isEqualTo(VERSION);
            assertThat(image.materialFileId()).isEqualTo(FILE);
            assertThat(image.unitRef()).isEqualTo("p=3");
        });
        assertThat(adapter.evidenceImages(VERSION, otherFile, "p=3")).isEmpty();
    }

    @Test
    void directImageEvidenceUsesTheConfirmedOriginalObjectAndNonImageEvidenceIsEmpty() {
        MaterialFileEntity imageFile = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "diagram.png",
                "image/png", DERIVED_BYTES.length, NOW);
        imageFile.confirm(OBJECT, DERIVED_BYTES.length, "original-checksum");
        when(files.active(VERSION, false)).thenReturn(Optional.of(imageFile));
        when(files.find(FILE, false)).thenReturn(Optional.of(imageFile));
        MaterialExtractionEntity extraction = readyExtraction(0, MaterialExtractions.fingerprint(imageFile));
        when(extractions.latest(VERSION)).thenReturn(Optional.of(extraction));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(confirmedObject(OBJECT, DERIVED_BYTES.length,
                "original-checksum", "image/png")));

        List<MaterialSourcePorts.EvidenceImage> found = adapter.evidenceImages(VERSION, FILE, "file=diagram.png");

        assertThat(found).singleElement().satisfies(image -> {
            assertThat(image.objectId()).isEqualTo(OBJECT);
            assertThat(image.unitType()).isEqualTo("FILE_NAME");
            assertThat(image.locator()).isEqualTo("file=diagram.png");
        });
        assertThat(adapter.evidenceImages(VERSION, FILE, "p=1")).isEmpty();
    }

    @Test
    void readImageRequiresCurrentEpochDerivedBindingAndExactSize() throws Exception {
        MaterialExtractionEntity extraction = readyExtraction(2);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(extraction));
        MaterialExtractionImageEntity image = new MaterialExtractionImageEntity(IMAGE_ROW, EXTRACTION, 2, FILE,
                OBJECT, DERIVED_OBJECT, "PAGE", "p=3", 1, "DERIVED", "image/png", "checksum-image");
        when(images.findByExtractionAndDerivedObjectId(EXTRACTION, DERIVED_OBJECT))
                .thenReturn(Optional.of(image));
        when(objects.find(DERIVED_OBJECT, false)).thenReturn(Optional.of(confirmedObject(DERIVED_OBJECT,
                DERIVED_BYTES.length, "checksum-image", "image/png")));
        doAnswer(call -> {
            java.util.function.Consumer<byte[]> consumer = call.getArgument(2);
            consumer.accept(DERIVED_BYTES);
            return null;
        }).when(storage).read(any(), anyLong(), any());

        assertThat(adapter.readImage(VERSION, FILE, DERIVED_OBJECT, DERIVED_BYTES.length))
                .hasValueSatisfying(bytes -> assertThat(bytes).isEqualTo(DERIVED_BYTES));
        assertThat(adapter.readImage(VERSION, FILE, DERIVED_OBJECT, DERIVED_BYTES.length + 1)).isEmpty();
        when(images.findByExtractionAndDerivedObjectId(EXTRACTION, DERIVED_OBJECT)).thenReturn(Optional.empty());
        assertThat(adapter.readImage(VERSION, FILE, DERIVED_OBJECT, DERIVED_BYTES.length)).isEmpty();
        when(images.findByExtractionAndDerivedObjectId(EXTRACTION, DERIVED_OBJECT))
                .thenReturn(Optional.of(image));
        when(extractions.latest(VERSION)).thenReturn(Optional.of(versionedExtraction(MaterialExtractionState.READY,
                MaterialExtractions.fingerprint(FILE, UUID.randomUUID()))));
        assertThat(adapter.readImage(VERSION, FILE, DERIVED_OBJECT, DERIVED_BYTES.length)).isEmpty();
        verify(storage, never()).delete(any());
    }

    @Test
    void citationOpenPreservesVisitConflictAndSeparatesStorageFromSourceRejection() {
        UUID visits = UUID.randomUUID();
        when(access.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE, SECTION, VISIT, NOW))
                .thenReturn("https://oss.example/get");
        assertThat(adapter.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE, SECTION,
                VISIT, NOW).redirectUrl()).isEqualTo("https://oss.example/get");

        org.mockito.Mockito.doThrow(MaterialFailure.conflict("VISIT_TARGET_CONFLICT", "different target"))
                .when(access).openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any());
        MaterialSourcePorts.OpenResult conflict = adapter.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION,
                FILE, COURSE, SECTION, VISIT, NOW);
        assertThat(conflict.failureCode()).isEqualTo("VISIT_TARGET_CONFLICT");
        assertThat(conflict.unavailable()).isFalse();

        org.mockito.Mockito.doThrow(MaterialFailure.forbidden("MATERIAL_OFF_SHELF", "taken down"))
                .when(access).openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(adapter.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE, SECTION,
                visits, NOW).failureCode()).isEqualTo("SOURCE_UNAVAILABLE");

        org.mockito.Mockito.doThrow(MaterialFailure.unavailable("storage down"))
                .when(access).openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any());
        MaterialSourcePorts.OpenResult unavailable = adapter.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL,
                VERSION, FILE, COURSE, SECTION, visits, NOW);
        assertThat(unavailable.unavailable()).isTrue();
        assertThat(unavailable.failureCode()).isEqualTo("STORAGE_UNAVAILABLE");

        org.mockito.Mockito.doThrow(new IllegalStateException("unexpected"))
                .when(access).openCitation(any(), any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(adapter.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE, SECTION,
                visits, NOW).failureCode()).isEqualTo("DEPENDENCY_UNAVAILABLE");
    }

    private static MaterialVersionEntity availableVersion() {
        return version(MaterialVersionStatus.AVAILABLE);
    }

    private static MaterialVersionEntity version(MaterialVersionStatus status) {
        MaterialVersionEntity version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        if (status == MaterialVersionStatus.EDITING) {
            return version;
        }
        version.submit(MaterialExtractions.fingerprint(FILE, OBJECT), NOW);
        if (status == MaterialVersionStatus.AVAILABLE || status == MaterialVersionStatus.SUPERSEDED
                || status == MaterialVersionStatus.OFF_SHELF) {
            version.approve("hash");
            version.activate(NOW);
        }
        if (status == MaterialVersionStatus.SUPERSEDED) {
            version.supersede();
        }
        if (status == MaterialVersionStatus.OFF_SHELF) {
            version.offShelf(NOW);
        }
        return version;
    }

    private static MaterialFileEntity file() {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        return file;
    }

    private static MaterialExtractionEntity readyExtraction(int attempt) {
        return readyExtraction(attempt, MaterialExtractions.fingerprint(FILE, OBJECT));
    }

    private static MaterialExtractionEntity readyExtraction(int attempt, String fingerprint) {
        MaterialExtractionEntity extraction = new MaterialExtractionEntity(EXTRACTION, VERSION, MATERIAL,
                fingerprint, attempt, NOW);
        extraction.ready(1, 5, "hash", NOW);
        return extraction;
    }

    private static MaterialExtractionEntity versionedExtraction(
            io.github.iy88.project2.material.kernel.MaterialExtractionState state, String fingerprint) {
        MaterialExtractionEntity extraction = new MaterialExtractionEntity(EXTRACTION, VERSION, MATERIAL,
                fingerprint, 3, NOW);
        if (state == io.github.iy88.project2.material.kernel.MaterialExtractionState.READY) {
            extraction.ready(1, 5, "hash", NOW);
        }
        return extraction;
    }

    private static MaterialObjectEntity confirmedObject(UUID id, long size, String checksum, String mediaType) {
        MaterialObjectEntity object = new MaterialObjectEntity(id, "material/object/" + id, mediaType, NOW);
        object.confirm(size, checksum, "SHA-256", mediaType);
        return object;
    }

    private static void setBlockId(MaterialExtractionBlockEntity block, long id) throws Exception {
        Field field = MaterialExtractionBlockEntity.class.getDeclaredField("id");
        field.setAccessible(true);
        field.set(block, id);
    }
}
