package io.github.iy88.project2.material.access;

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
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Material source adapter for QA dependency checks, evidence media and exact citation opening. */
@Component
public class MaterialSourcePortsAdapter implements MaterialSourcePorts {
    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialExtractionRepository extractions;
    private final MaterialExtractionBlockRepository blocks;
    private final MaterialExtractionImageRepository images;
    private final MaterialExtractionBlockImageRepository blockImages;
    private final MaterialObjectRepository objects;
    private final MaterialObjectStorage storage;
    private final MaterialAccess access;
    private final CoursePorts courses;

    public MaterialSourcePortsAdapter(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialExtractionRepository extractions,
            MaterialExtractionBlockRepository blocks, MaterialExtractionImageRepository images,
            MaterialExtractionBlockImageRepository blockImages, MaterialObjectRepository objects,
            MaterialObjectStorage storage, MaterialAccess access, CoursePorts courses) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.extractions = extractions;
        this.blocks = blocks;
        this.images = images;
        this.blockImages = blockImages;
        this.objects = objects;
        this.storage = storage;
        this.access = access;
        this.courses = courses;
    }

    @Override
    public FrozenBlocks readActiveBlocks(UUID materialVersionId) {
        ReadyBlocksContext context = requireReadyBlocksContext(materialVersionId);
        Map<Long, List<ImageRef>> refsByBlock = groupBlockImageRefs(context);
        List<Block> result = new ArrayList<>();
        for (MaterialExtractionBlockEntity block : blocks.byExtraction(context.extraction().id())) {
            if (!context.file().id().equals(block.fileId())
                    || context.file().objectId() == null
                    || !context.file().objectId().equals(block.objectId())) {
                throw MaterialFailure.conflict("EXTRACTION_SOURCE_MISMATCH",
                        "The extraction block belongs to a different frozen file.");
            }
            result.add(toBlock(block, materialVersionId, context,
                    refsByBlock.getOrDefault(block.id(), List.of())));
        }
        VersionSnapshot snapshot = context.snapshot();
        return new FrozenBlocks(snapshot.materialId(), materialVersionId, snapshot.fileId(), snapshot.objectId(),
                snapshot.fileName(), snapshot.mediaType(), snapshot.materialName(), snapshot.versionNote(),
                snapshot.effectiveAt(), snapshot.versionStatus(), snapshot.fileSetFingerprint(),
                snapshot.extractionAttempt(), snapshot.contentHash(), result);
    }

    private ReadyBlocksContext requireReadyBlocksContext(UUID materialVersionId) {
        VersionSnapshot snapshot = findVersionSnapshot(materialVersionId)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        if (!isOpenable(materialVersionId).openable()) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        if (versions.find(materialVersionId, false).isEmpty()) {
            throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found.");
        }
        MaterialExtractionEntity extraction = extractions.latest(materialVersionId)
                .orElseThrow(() -> MaterialFailure.conflict("EXTRACTION_NOT_READY", "Extraction is not ready."));
        if (extraction.status() == MaterialExtractionState.FAILED) {
            throw MaterialFailure.conflict("EXTRACTION_FAILED", "Extraction failed.");
        }
        if (extraction.status() != MaterialExtractionState.READY) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_READY", "Extraction is not ready.");
        }
        if (!snapshot.fileSetFingerprint().equals(extraction.sourceFileSetFingerprint())) {
            throw MaterialFailure.conflict("EXTRACTION_SOURCE_MISMATCH",
                    "The extraction result belongs to a different source.");
        }
        MaterialFileEntity file = files.find(snapshot.fileId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found."));
        if (file.uploadState() != MaterialUploadState.CONFIRMED || file.objectId() == null
                || !snapshot.fileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            throw MaterialFailure.conflict("EXTRACTION_SOURCE_MISMATCH",
                    "The confirmed file no longer matches the frozen source.");
        }
        MaterialObjectEntity object = file.objectId() == null ? null
                : objects.find(file.objectId(), false).orElse(null);
        boolean imageFile = file.mediaType() != null && file.mediaType().startsWith("image/");
        return new ReadyBlocksContext(snapshot, extraction, file, object, imageFile);
    }

    private Map<Long, List<ImageRef>> groupBlockImageRefs(ReadyBlocksContext context) {
        Map<UUID, MaterialExtractionImageEntity> imageRows = new HashMap<>();
        for (MaterialExtractionImageEntity image : images.byExtraction(context.extraction().id())) {
            imageRows.put(image.id(), image);
        }
        Map<Long, List<ImageRef>> refsByBlock = new HashMap<>();
        for (MaterialExtractionBlockImageEntity relation : blockImages.byExtraction(context.extraction().id())) {
            MaterialExtractionImageEntity image = imageRows.get(relation.imageId());
            if (image == null || !relation.fileId().equals(context.file().id())
                    || relation.attempt() != context.extraction().attempt()
                    || !image.fileId().equals(context.file().id())
                    || image.attempt() != context.extraction().attempt()
                    || (image.sourceObjectId() != null
                            && !image.sourceObjectId().equals(context.file().objectId()))) {
                continue;
            }
            refsByBlock.computeIfAbsent(relation.blockId(), ignored -> new ArrayList<>())
                    .add(new ImageRef(image.id(), image.derivedObjectId(), image.kind(), image.unitType(),
                            image.unitRef(), image.imageOrdinal(), image.mediaType(), relation.relationType(),
                            relation.ordinal(), image.checksum()));
        }
        return refsByBlock;
    }

    private Block toBlock(MaterialExtractionBlockEntity block, UUID materialVersionId,
            ReadyBlocksContext context, List<ImageRef> linkedRefs) {
        List<ImageRef> imageRefs = new ArrayList<>(linkedRefs);
        if (imageRefs.isEmpty() && context.imageFile() && context.object() != null
                && "CONFIRMED".equals(context.object().objectStatus())
                && context.object().checksum() != null) {
            UUID directImageId = imageId(materialVersionId, context.file().id(), "ORIGINAL");
            imageRefs.add(new ImageRef(directImageId, context.object().id(), "ORIGINAL", "FILE_NAME",
                    block.unitRef(), 1, context.file().mediaType(), "LOCATION", 1,
                    context.object().checksum()));
        }
        UUID blockId = UUID.nameUUIDFromBytes(
                (context.extraction().id() + ":" + block.ordinal()).getBytes(StandardCharsets.UTF_8));
        return new Block(blockId, block.fileId(), block.objectId(), context.file().fileName(), block.ordinal(),
                block.unitType(), block.unitRef(), block.text(), imageRefs);
    }

    private record ReadyBlocksContext(VersionSnapshot snapshot, MaterialExtractionEntity extraction,
            MaterialFileEntity file, MaterialObjectEntity object, boolean imageFile) { }

    @Override
    public Optional<VersionSnapshot> findVersionSnapshot(UUID materialVersionId) {
        MaterialVersionEntity version = versions.find(materialVersionId, false).orElse(null);
        if (version == null) {
            return Optional.empty();
        }
        MaterialEntity material = materials.find(version.materialId(), false).orElse(null);
        if (material == null) {
            return Optional.empty();
        }
        MaterialFileEntity file = files.active(materialVersionId, false).orElse(null);
        MaterialExtractionEntity extraction = extractions.latest(materialVersionId).orElse(null);
        boolean bound = !courses.activeProjection(List.of(), List.of(material.id())).bindings().isEmpty();
        return Optional.of(new VersionSnapshot(material.id(), version.id(),
                file == null ? null : file.id(), file == null ? null : file.fileName(),
                file == null ? null : file.mediaType(), file == null ? null : file.objectId(),
                material.name(), version.versionNote(), version.effectiveAt(), version.status().name(),
                version.fileSetFingerprint(), extraction == null ? 0 : extraction.attempt(),
                extraction == null ? null : extraction.contentHash(), bound));
    }

    @Override
    public Openable isOpenable(UUID materialVersionId) {
        VersionSnapshot snapshot = findVersionSnapshot(materialVersionId).orElse(null);
        if (snapshot == null) {
            return new Openable(false, "MATERIAL_NOT_FOUND");
        }
        if ("SUPERSEDED".equals(snapshot.versionStatus())) {
            return new Openable(false, "MATERIAL_VERSION_SUPERSEDED");
        }
        if ("OFF_SHELF".equals(snapshot.versionStatus())) {
            return new Openable(false, "MATERIAL_OFF_SHELF");
        }
        if (!"AVAILABLE".equals(snapshot.versionStatus())) {
            return new Openable(false, "MATERIAL_NOT_PUBLIC");
        }
        if (!snapshot.publiclyBound()) {
            return new Openable(false, "MATERIAL_NOT_PUBLIC");
        }
        MaterialFileEntity file = files.active(materialVersionId, false).orElse(null);
        if (file == null || file.objectId() == null || file.uploadState() != MaterialUploadState.CONFIRMED) {
            return new Openable(false, "MATERIAL_NOT_PUBLIC");
        }
        return new Openable(true, null);
    }

    @Override
    // A failed availability read must not roll back the caller's QA snapshot transaction.
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Map<CitationSource, CitationAvailability> citationAvailability(Collection<CitationSource> sources) {
        if (sources.isEmpty()) {
            return Map.of();
        }
        Set<CitationSource> ready = citationFileNames(sources).keySet();
        Set<UUID> materialIds = new HashSet<>();
        for (CitationSource source : sources) {
            if (ready.contains(source)) {
                materialIds.add(source.materialId());
            }
        }
        Set<UUID> publiclyBound = materialIds.isEmpty() ? Set.of() : courses.publiclyBoundMaterials(materialIds);
        Map<CitationSource, CitationAvailability> result = new HashMap<>();
        for (CitationSource source : sources) {
            boolean available = ready.contains(source) && publiclyBound.contains(source.materialId());
            result.put(source, available ? CitationAvailability.AVAILABLE : CitationAvailability.UNAVAILABLE);
        }
        return Map.copyOf(result);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<CitationSource, String> citationFileNames(Collection<CitationSource> sources) {
        if (sources.isEmpty()) {
            return Map.of();
        }
        Set<UUID> versionIds = new HashSet<>();
        for (CitationSource source : sources) {
            versionIds.add(source.versionId());
        }
        Map<CitationSource, String> names = new HashMap<>(files.openableCitationFiles(versionIds));
        names.keySet().retainAll(sources);
        return Map.copyOf(names);
    }

    @Override
    public List<EvidenceImage> evidenceImages(UUID materialVersionId, UUID materialFileId, String unitRef) {
        EvidenceSource source = resolveEvidenceSource(materialVersionId, materialFileId);
        if (source == null) {
            return List.of();
        }
        List<EvidenceImage> result = new ArrayList<>();
        for (MaterialExtractionImageEntity image : images.byExtractionAndFileAndRef(
                source.extraction().id(), materialFileId, unitRef)) {
            if (!source.file().id().equals(image.fileId())
                    || image.attempt() != source.extraction().attempt()
                    || !source.file().objectId().equals(image.sourceObjectId())) {
                continue;
            }
            EvidenceImage mapped = toEvidenceImage(image, materialVersionId, materialFileId, unitRef,
                    source.snapshot());
            if (mapped != null) {
                result.add(mapped);
            }
        }
        if (result.isEmpty()) {
            result.addAll(directImageEvidence(source, materialVersionId, materialFileId, unitRef));
        }
        return result;
    }

    private EvidenceSource resolveEvidenceSource(UUID materialVersionId, UUID materialFileId) {
        if (!isOpenable(materialVersionId).openable()) {
            return null;
        }
        VersionSnapshot snapshot = findVersionSnapshot(materialVersionId).orElse(null);
        if (snapshot == null || snapshot.fileId() == null || !snapshot.fileId().equals(materialFileId)) {
            return null;
        }
        MaterialFileEntity file = files.find(materialFileId, false).orElse(null);
        if (file == null || !file.versionId().equals(materialVersionId) || file.objectId() == null
                || !file.uploadState().equals(MaterialUploadState.CONFIRMED)) {
            return null;
        }
        MaterialExtractionEntity extraction = extractions.latest(materialVersionId).orElse(null);
        if (extraction == null || extraction.status() != MaterialExtractionState.READY
                || !extraction.sourceFileSetFingerprint().equals(snapshot.fileSetFingerprint())
                || !extraction.sourceFileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            return null;
        }
        return new EvidenceSource(file, extraction, snapshot);
    }

    private EvidenceImage toEvidenceImage(MaterialExtractionImageEntity image, UUID materialVersionId,
            UUID materialFileId, String unitRef, VersionSnapshot snapshot) {
        MaterialObjectEntity object = objects.find(image.derivedObjectId(), false).orElse(null);
        if (object == null || object.sizeBytes() == null || object.checksum() == null
                || !"CONFIRMED".equals(object.objectStatus())) {
            return null;
        }
        return new EvidenceImage(image.id(), image.derivedObjectId(), snapshot.materialId(),
                materialVersionId, materialFileId, image.unitType(), image.unitRef(), image.imageOrdinal(),
                image.mediaType(), unitRef, image.checksum(), object.sizeBytes());
    }

    private List<EvidenceImage> directImageEvidence(EvidenceSource source, UUID materialVersionId,
            UUID materialFileId, String unitRef) {
        MaterialFileEntity file = source.file();
        String locator = "file=" + file.fileName();
        if (file.mediaType() == null || !file.mediaType().startsWith("image/") || !locator.equals(unitRef)) {
            return List.of();
        }
        MaterialObjectEntity object = objects.find(file.objectId(), false).orElse(null);
        if (object == null || object.sizeBytes() == null || object.checksum() == null
                || !"CONFIRMED".equals(object.objectStatus())) {
            return List.of();
        }
        return List.of(new EvidenceImage(imageId(materialVersionId, file.id(), "ORIGINAL"),
                object.id(), source.snapshot().materialId(), materialVersionId, materialFileId, "FILE_NAME",
                unitRef, 1, file.mediaType(), locator, object.checksum(), object.sizeBytes()));
    }

    private record EvidenceSource(MaterialFileEntity file, MaterialExtractionEntity extraction,
            VersionSnapshot snapshot) { }

    @Override
    public Optional<byte[]> readImage(UUID materialVersionId, UUID materialFileId, UUID objectId,
            long sizeBytes) throws IOException {
        if (!isOpenable(materialVersionId).openable()) {
            return Optional.empty();
        }
        if (materialFileId == null || objectId == null) {
            return Optional.empty();
        }
        MaterialFileEntity file = files.find(materialFileId, false).orElse(null);
        MaterialFileEntity active = files.active(materialVersionId, false).orElse(null);
        if (!isReadableFile(file, active, materialVersionId)) {
            return Optional.empty();
        }
        boolean original = file.objectId().equals(objectId);
        if (!original && !isCurrentDerivedObject(materialVersionId, materialFileId, objectId, file)) {
            return Optional.empty();
        }
        MaterialObjectEntity object = objects.find(objectId, false).orElse(null);
        if (!isReadableObject(object, sizeBytes)) {
            return Optional.empty();
        }
        byte[][] holder = new byte[1][];
        storage.read(object.objectKey(), sizeBytes, bytes -> holder[0] = bytes);
        return Optional.ofNullable(holder[0]);
    }

    private static boolean isReadableFile(MaterialFileEntity file, MaterialFileEntity active,
            UUID materialVersionId) {
        return file != null && active != null && active.id().equals(file.id())
                && file.versionId().equals(materialVersionId)
                && file.uploadState() == MaterialUploadState.CONFIRMED && file.objectId() != null;
    }

    private static boolean isReadableObject(MaterialObjectEntity object, long sizeBytes) {
        return object != null && object.sizeBytes() != null && object.sizeBytes() == sizeBytes
                && "CONFIRMED".equals(object.objectStatus());
    }

    private boolean isCurrentDerivedObject(UUID materialVersionId, UUID materialFileId, UUID objectId,
            MaterialFileEntity file) {
        MaterialExtractionEntity latest = extractions.latest(materialVersionId).orElse(null);
        if (latest == null || latest.status() != MaterialExtractionState.READY
                || !latest.sourceFileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            return false;
        }
        MaterialExtractionImageEntity image = images
                .findByExtractionAndDerivedObjectId(latest.id(), objectId).orElse(null);
        return image != null && image.fileId().equals(materialFileId)
                && image.fileId().equals(file.id())
                && image.attempt() == latest.attempt()
                && file.objectId().equals(image.sourceObjectId());
    }

    @Override
    public void lockSources(List<UUID> materialVersionIds, List<UUID> currentMaterialIds) {
        if (materialVersionIds == null || materialVersionIds.isEmpty()) {
            return;
        }
        Map<UUID, UUID> materialByVersion = new HashMap<>();
        for (UUID versionId : new HashSet<>(materialVersionIds)) {
            if (versionId == null) {
                continue;
            }
            versions.find(versionId, false).ifPresent(version -> materialByVersion.put(versionId, version.materialId()));
        }
        // Use the same database UUID order as evidence activation, including across the sign bit.
        // Taking history and current evidence in separate batches could invert the parent locks.
        Set<UUID> materialIds = new HashSet<>(materialByVersion.values());
        materialIds.addAll(currentMaterialIds);
        var locked = materials.lockByIds(List.copyOf(materialIds));
        materials.refreshLocked(locked);
        List<UUID> versionIds = new ArrayList<>(materialByVersion.keySet());
        versionIds.sort((left, right) -> {
            int compared = materialByVersion.get(left).compareTo(materialByVersion.get(right));
            return compared == 0 ? left.compareTo(right) : compared;
        });
        for (UUID versionId : versionIds) {
            versions.find(versionId, true);
        }
    }

    @Override
    public OpenResult openCitation(UUID actorId, AccessLevel accessLevel, UUID materialId,
            UUID materialVersionId, UUID materialFileId, UUID courseId, UUID sectionId, UUID visitId,
            Instant now) {
        if (actorId == null || materialId == null || materialVersionId == null || materialFileId == null) {
            return OpenResult.sourceUnavailable();
        }
        try {
            return OpenResult.opened(access.openCitation(actorId, accessLevel, materialId, materialVersionId,
                    materialFileId, courseId, sectionId, visitId, now));
        } catch (MaterialFailure failure) {
            if ("VISIT_TARGET_CONFLICT".equals(failure.code())) {
                return new OpenResult(null, "VISIT_TARGET_CONFLICT", false);
            }
            if (failure.statusCode() >= 500) {
                return OpenResult.unavailable("STORAGE_UNAVAILABLE");
            }
            return OpenResult.sourceUnavailable();
        } catch (RuntimeException failure) {
            return OpenResult.unavailable("DEPENDENCY_UNAVAILABLE");
        }
    }

    private static UUID imageId(UUID materialVersionId, UUID fileId, String kind) {
        return UUID.nameUUIDFromBytes((materialVersionId + ":" + fileId + ":" + kind)
                .getBytes(StandardCharsets.UTF_8));
    }
}
