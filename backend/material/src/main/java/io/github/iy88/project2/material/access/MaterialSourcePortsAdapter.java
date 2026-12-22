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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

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
        if (extraction.status() != MaterialExtractionState.READY
                || !snapshot.fileSetFingerprint().equals(extraction.sourceFileSetFingerprint())) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_READY", "Extraction is not ready.");
        }
        MaterialFileEntity file = files.find(snapshot.fileId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found."));
        MaterialObjectEntity object = file.objectId() == null ? null
                : objects.find(file.objectId(), false).orElse(null);
        boolean imageFile = file.mediaType() != null && file.mediaType().startsWith("image/");
        UUID directImageId = imageFile ? imageId(materialVersionId, file.id(), "ORIGINAL") : null;
        Map<UUID, MaterialExtractionImageEntity> imageRows = new HashMap<>();
        for (MaterialExtractionImageEntity image : images.byExtraction(extraction.id())) {
            imageRows.put(image.id(), image);
        }
        Map<Long, List<ImageRef>> refsByBlock = new HashMap<>();
        for (MaterialExtractionBlockImageEntity relation : blockImages.byExtraction(extraction.id())) {
            MaterialExtractionImageEntity image = imageRows.get(relation.imageId());
            if (image == null || !relation.fileId().equals(file.id())) {
                continue;
            }
            refsByBlock.computeIfAbsent(relation.blockId(), ignored -> new ArrayList<>())
                    .add(new ImageRef(image.id(), image.derivedObjectId(), image.kind(), image.unitType(),
                            image.unitRef(), image.imageOrdinal(), image.mediaType(), relation.relationType(),
                            relation.ordinal(), image.checksum()));
        }
        List<Block> result = new ArrayList<>();
        for (MaterialExtractionBlockEntity block : blocks.byExtraction(extraction.id())) {
            UUID blockId = UUID.nameUUIDFromBytes((extraction.id() + ":" + block.ordinal())
                    .getBytes(StandardCharsets.UTF_8));
            List<ImageRef> imageRefs = new ArrayList<>(refsByBlock.getOrDefault(block.id(), List.of()));
            if (imageRefs.isEmpty() && imageFile && directImageId != null && object != null) {
                imageRefs.add(new ImageRef(directImageId, object.id(), "ORIGINAL", "FILE_NAME", block.unitRef(),
                        1, file.mediaType(), "LOCATION", 1, object.checksum()));
            }
            result.add(new Block(blockId, block.fileId(), block.objectId(), file.fileName(), block.ordinal(),
                    block.unitType(), block.unitRef(), block.text(), imageRefs));
        }
        return new FrozenBlocks(snapshot.materialId(), materialVersionId, snapshot.fileId(), snapshot.objectId(),
                snapshot.fileName(), snapshot.mediaType(), snapshot.materialName(), snapshot.versionNote(),
                snapshot.effectiveAt(), snapshot.versionStatus(), snapshot.fileSetFingerprint(),
                snapshot.extractionAttempt(), snapshot.contentHash(), result);
    }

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
        boolean bound = !courses.activeProjection(List.of(), List.of(material.id())).sectionBindings().isEmpty();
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
    public List<EvidenceImage> evidenceImages(UUID materialVersionId, UUID materialFileId, String unitRef) {
        if (!isOpenable(materialVersionId).openable()) {
            return List.of();
        }
        MaterialFileEntity file = files.find(materialFileId, false).orElse(null);
        if (file == null || !file.versionId().equals(materialVersionId) || file.objectId() == null
                || !file.uploadState().equals(MaterialUploadState.CONFIRMED)) {
            return List.of();
        }
        MaterialExtractionEntity extraction = extractions.latest(materialVersionId).orElse(null);
        if (extraction == null || extraction.status() != MaterialExtractionState.READY
                || !extraction.sourceFileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            return List.of();
        }
        VersionSnapshot snapshot = findVersionSnapshot(materialVersionId).orElse(null);
        if (snapshot == null) {
            return List.of();
        }
        List<EvidenceImage> result = new ArrayList<>();
        for (MaterialExtractionImageEntity image : images.byExtractionAndFileAndRef(extraction.id(),
                materialFileId, unitRef)) {
            MaterialObjectEntity object = objects.find(image.derivedObjectId(), false).orElse(null);
            if (object == null || object.sizeBytes() == null || object.checksum() == null
                    || !"CONFIRMED".equals(object.objectStatus())) {
                continue;
            }
            result.add(new EvidenceImage(image.id(), image.derivedObjectId(), snapshot.materialId(),
                    materialVersionId, materialFileId, image.unitType(), image.unitRef(), image.imageOrdinal(),
                    image.mediaType(), unitRef, image.checksum(), object.sizeBytes()));
        }
        if (result.isEmpty() && file.mediaType() != null && file.mediaType().startsWith("image/")) {
            String locator = "file=" + file.fileName();
            if (locator.equals(unitRef)) {
                MaterialObjectEntity object = objects.find(file.objectId(), false).orElse(null);
                if (object != null && object.sizeBytes() != null && object.checksum() != null) {
                    result.add(new EvidenceImage(imageId(materialVersionId, file.id(), "ORIGINAL"),
                            object.id(), snapshot.materialId(), materialVersionId, materialFileId, "FILE_NAME",
                            unitRef, 1, file.mediaType(), locator, object.checksum(), object.sizeBytes()));
                }
            }
        }
        return result;
    }

    @Override
    public Optional<byte[]> readImage(UUID materialVersionId, UUID materialFileId, UUID objectId,
            long sizeBytes) throws IOException {
        if (!isOpenable(materialVersionId).openable()) {
            return Optional.empty();
        }
        MaterialFileEntity file = files.find(materialFileId, false).orElse(null);
        if (file == null || !file.versionId().equals(materialVersionId)) {
            return Optional.empty();
        }
        boolean original = file.objectId() != null && file.objectId().equals(objectId);
        if (!original) {
            MaterialExtractionImageEntity image = images.findByDerivedObjectId(objectId).orElse(null);
            if (image == null || !image.fileId().equals(materialFileId)) {
                return Optional.empty();
            }
            MaterialExtractionEntity extraction = extractions.find(image.extractionId(), false).orElse(null);
            MaterialExtractionEntity latest = extractions.latest(materialVersionId).orElse(null);
            if (extraction == null || latest == null || !latest.id().equals(extraction.id())
                    || latest.status() != MaterialExtractionState.READY
                    || !latest.sourceFileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
                return Optional.empty();
            }
        }
        MaterialObjectEntity object = objects.find(objectId, false).orElse(null);
        if (object == null || object.sizeBytes() == null || object.sizeBytes() != sizeBytes
                || !"CONFIRMED".equals(object.objectStatus())) {
            return Optional.empty();
        }
        byte[][] holder = new byte[1][];
        storage.read(object.objectKey(), sizeBytes, bytes -> holder[0] = bytes);
        return Optional.ofNullable(holder[0]);
    }

    @Override
    public void lockSources(List<UUID> materialVersionIds) {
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
        List<UUID> materialIds = new ArrayList<>(new HashSet<>(materialByVersion.values()));
        materialIds.sort(Comparator.naturalOrder());
        for (UUID materialId : materialIds) {
            materials.find(materialId, true);
        }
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
        try {
            return OpenResult.opened(access.openCitation(actorId, accessLevel, materialId, materialVersionId,
                    materialFileId, courseId, sectionId, visitId, now));
        } catch (MaterialFailure failure) {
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
