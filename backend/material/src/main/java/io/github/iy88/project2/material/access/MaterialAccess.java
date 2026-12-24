package io.github.iy88.project2.material.access;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Authorized opening of a material. A formal open reads the current context, signs outside any
 * transaction, then locks and revalidates the binding and original before committing one material
 * open fact with its projection task. Any change during signing rejects the old request instead of
 * returning a stale link.
 */
@Service
public class MaterialAccess {
    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialOpenFactRepository facts;
    private final MaterialOpenFeedHeadRepository feedHead;
    private final MaterialUploads uploads;
    private final CoursePorts courses;
    private final TransactionTemplate transactions;
    private final MaterialOpenProjectionOutbox projectionOutbox;

    public MaterialAccess(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialOpenFactRepository facts,
            MaterialOpenFeedHeadRepository feedHead, MaterialUploads uploads,
            CoursePorts courses, PlatformTransactionManager transactionManager,
            MaterialOpenProjectionOutbox projectionOutbox) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.facts = facts;
        this.feedHead = feedHead;
        this.uploads = uploads;
        this.courses = courses;
        this.transactions = new TransactionTemplate(transactionManager);
        this.projectionOutbox = projectionOutbox;
    }

    /**
     * Direct material link. The optional source context is kept only when the course slice confirms
     * a current published binding; otherwise the fact records a direct link with no course context.
     */
    public String open(UUID actorId, io.github.iy88.project2.core.security.access.AccessLevel level,
            UUID materialId, UUID versionId, UUID fileId, String source, UUID courseId, UUID sectionId,
            UUID visitId, Instant now) {
        Selection first = transactions.execute(status ->
                readDirect(materialId, versionId, fileId, source, courseId, sectionId, false));
        String signed = uploads.signObject(first.objectKey(), now);
        UUID resolvedVisit = visitId == null ? UUID.randomUUID() : visitId;
        transactions.executeWithoutResult(status -> {
            Selection current = readDirect(materialId, versionId, fileId, source, courseId, sectionId, true);
            requireUnchanged(first, current);
            recordFact(actorId, level, current, resolvedVisit, now);
        });
        return signed;
    }

    /**
     * Verified published section reference; the course context comes from the course slice. An
     * optional versionId pins the displayed material version; when omitted the current available
     * version is resolved.
     */
    public String openReference(UUID actorId, io.github.iy88.project2.core.security.access.AccessLevel level,
            UUID courseId, UUID contentId, UUID sectionId, UUID referenceId, UUID versionId, UUID visitId,
            Instant now) {
        Selection first = transactions.execute(status ->
                readReference(actorId, courseId, contentId, sectionId, referenceId, versionId, false));
        String signed = first.download()
                ? uploads.signDownload(first.objectKey(), first.file().fileName(), now)
                : uploads.signObject(first.objectKey(), now);
        UUID resolvedVisit = visitId == null ? UUID.randomUUID() : visitId;
        transactions.executeWithoutResult(status -> {
            Selection current = readReference(actorId, courseId, contentId, sectionId, referenceId, versionId,
                    true);
            requireUnchanged(first, current);
            recordFact(actorId, level, current, resolvedVisit, now);
        });
        return signed;
    }

    /**
     * Exact historical citation open. The source is always REFERENCE; verified course/section context
     * is copied from the bound section when available, otherwise only the MATERIAL fact is recorded.
     */
    public String openCitation(UUID actorId, io.github.iy88.project2.core.security.access.AccessLevel level,
            UUID materialId, UUID versionId, UUID fileId, UUID courseId, UUID sectionId, UUID visitId,
            Instant now) {
        Selection first = transactions.execute(status ->
                readCitation(materialId, versionId, fileId, courseId, sectionId, false));
        String signed = uploads.signObject(first.objectKey(), now);
        UUID resolvedVisit = visitId == null ? UUID.randomUUID() : visitId;
        transactions.executeWithoutResult(status -> {
            Selection current = readCitation(materialId, versionId, fileId, courseId, sectionId, true);
            requireUnchanged(first, current);
            recordFact(actorId, level, current, resolvedVisit, now);
        });
        return signed;
    }

    /** Draft previews never record visits. Only material maintainers and admins may see private revisions. */
    @Transactional(readOnly = true)
    public String previewDraftReference(UUID actorId, boolean admin, UUID courseId, UUID contentId,
            long draftRevision, UUID sectionId, UUID referenceId, Instant now) {
        CoursePorts.SectionReference reference = courses.resolveDraftReference(new CoursePorts.Subject(actorId),
                new CoursePorts.DraftAccessContext(courseId, contentId, draftRevision), sectionId, referenceId);
        MaterialEntity material = materials.find(reference.binding().materialId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        requireLogicalFile(material, reference.logicalFileId());
        MaterialFileEntity file = admin || material.currentMaintainerId().equals(actorId)
                ? bindableFile(material) : publicPreviewFile(material);
        if (file.objectId() == null || file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "The file is not confirmed.");
        }
        if (!displayCompatible(reference.displayMode(), file.mediaType())) {
            throw MaterialFailure.conflict("MATERIAL_NOT_OPENABLE", "The material cannot be displayed here.");
        }
        if (reference.displayMode() == CoursePorts.DisplayMode.DOWNLOAD) {
            return uploads.signDownload(uploads.objectKey(file.objectId()), file.fileName(), now);
        }
        return uploads.signConfirmed(file.objectId(), now);
    }

    private Selection readDirect(UUID materialId, UUID versionId, UUID fileId, String source, UUID courseId,
            UUID sectionId, boolean lock) {
        MaterialEntity material = materials.find(materialId, lock)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        MaterialVersionEntity version = resolveVersion(material, versionId, lock);
        CoursePorts.ActiveProjection projection = requirePubliclyBound(materialId);
        MaterialFileEntity file = requireOpenableFile(version, fileId, lock);
        OpenContext context = resolveContext(projection, materialId, source, courseId, sectionId);
        String digest = digest(materialId, version.id(), file.id(), context.source(), context.courseId(),
                context.contentId(), context.sectionId());
        return new Selection(materialId, version.id(), file, context.source(), context.courseId(),
                context.contentId(), context.sectionId(), null, digest, uploads.objectKey(file.objectId()), false);
    }

    private Selection readCitation(UUID materialId, UUID versionId, UUID fileId, UUID courseId, UUID sectionId,
            boolean lock) {
        MaterialEntity material = materials.find(materialId, lock)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        if (versionId == null) {
            throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found.");
        }
        if (fileId == null) {
            throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material file not found.");
        }
        MaterialVersionEntity version = resolveVersion(material, versionId, lock);
        CoursePorts.ActiveProjection projection = requirePubliclyBound(materialId);
        MaterialFileEntity file = requireOpenableFile(version, fileId, lock);
        UUID verifiedCourse = null;
        UUID verifiedSection = null;
        UUID contentId = null;
        if (courseId != null) {
            for (CoursePorts.Binding binding : projection.sectionBindings()) {
                if (!binding.materialId().equals(materialId)
                        || !binding.section().courseId().equals(courseId)) {
                    continue;
                }
                if (verifiedCourse == null) {
                    verifiedCourse = courseId;
                    contentId = binding.section().contentId();
                }
                if (sectionId != null && sectionId.equals(binding.section().sectionId())) {
                    verifiedCourse = courseId;
                    contentId = binding.section().contentId();
                    verifiedSection = sectionId;
                    break;
                }
            }
        }
        String digest = digest(materialId, version.id(), file.id(), "REFERENCE", verifiedCourse, contentId,
                verifiedSection);
        return new Selection(materialId, version.id(), file, "REFERENCE", verifiedCourse, contentId,
                verifiedSection, null, digest, uploads.objectKey(file.objectId()), false);
    }

    private Selection readReference(UUID actorId, UUID courseId, UUID contentId, UUID sectionId, UUID referenceId,
            UUID versionId, boolean lock) {
        CoursePorts.SectionReference reference = courses.resolveReference(new CoursePorts.Subject(actorId),
                new CoursePorts.SectionContext(courseId, contentId, sectionId), referenceId);
        MaterialEntity material = materials.find(reference.binding().materialId(), lock)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        requireLogicalFile(material, reference.logicalFileId());
        MaterialVersionEntity version = resolveVersion(material, versionId, lock);
        requirePubliclyBound(material.id());
        MaterialFileEntity file = requireOpenableFile(version, null, lock);
        if (!displayCompatible(reference.displayMode(), file.mediaType())) {
            throw MaterialFailure.conflict("MATERIAL_NOT_OPENABLE", "The material cannot be displayed here.");
        }
        UUID content = reference.binding().section().contentId();
        String digest = digest(material.id(), version.id(), file.id(), "REFERENCE", courseId, content, sectionId);
        return new Selection(material.id(), version.id(), file, "REFERENCE", courseId, content, sectionId, referenceId, digest,
                uploads.objectKey(file.objectId()), reference.displayMode() == CoursePorts.DisplayMode.DOWNLOAD);
    }

    private static void requireUnchanged(Selection first, Selection current) {
        if (!first.materialId().equals(current.materialId())
                || !first.versionId().equals(current.versionId())
                || !first.file().id().equals(current.file().id())
                || !Objects.equals(first.file().objectId(), current.file().objectId())
                || first.download() != current.download()
                || !Objects.equals(first.file().fileName(), current.file().fileName())
                || !first.digest().equals(current.digest())) {
            throw MaterialFailure.conflict("MATERIAL_VERSION_SUPERSEDED",
                    "The material changed while the open request was being prepared.");
        }
    }

    private MaterialFileEntity publicPreviewFile(MaterialEntity material) {
        MaterialVersionEntity version = resolveVersion(material, null, false);
        requirePubliclyBound(material.id());
        return requireOpenableFile(version, null, false);
    }

    private MaterialFileEntity bindableFile(MaterialEntity material) {
        boolean unconfirmed = false;
        for (MaterialVersionEntity version : versions.byMaterial(material.id())) {
            if (version.status() != MaterialVersionStatus.EDITING
                    && version.status() != MaterialVersionStatus.PENDING_REVIEW
                    && version.status() != MaterialVersionStatus.AVAILABLE) {
                continue;
            }
            MaterialFileEntity file = files.active(version.id(), false).orElse(null);
            if (file == null) {
                continue;
            }
            if (file.uploadState() == MaterialUploadState.CONFIRMED) {
                return file;
            }
            unconfirmed = true;
        }
        if (unconfirmed) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "The file is not confirmed.");
        }
        throw MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found.");
    }

    private static void requireLogicalFile(MaterialEntity material, UUID logicalFileId) {
        if (!material.id().equals(logicalFileId)) {
            throw MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found.");
        }
    }

    private MaterialVersionEntity resolveVersion(MaterialEntity material, UUID versionId, boolean lock) {
        MaterialVersionEntity version = versionId == null
                ? versions.available(material.id(), lock).orElse(null)
                : versions.find(versionId, lock).orElse(null);
        if (version == null) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        if (!version.materialId().equals(material.id())) {
            throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found.");
        }
        MaterialVersionStatus status = version.status();
        if (status == MaterialVersionStatus.SUPERSEDED) {
            throw MaterialFailure.forbidden("MATERIAL_VERSION_SUPERSEDED", "The material version was superseded.");
        }
        if (status == MaterialVersionStatus.OFF_SHELF) {
            throw MaterialFailure.forbidden("MATERIAL_OFF_SHELF", "The material was taken down.");
        }
        if (status != MaterialVersionStatus.AVAILABLE) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        return version;
    }

    private CoursePorts.ActiveProjection requirePubliclyBound(UUID materialId) {
        CoursePorts.ActiveProjection projection = courses.activeProjection(List.of(), List.of(materialId));
        if (projection.sectionBindings().isEmpty()) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        return projection;
    }

    private static OpenContext resolveContext(CoursePorts.ActiveProjection projection, UUID materialId,
            String requestedSource, UUID courseId, UUID sectionId) {
        if (requestedSource == null || "DIRECT_LINK".equals(requestedSource) || courseId == null) {
            return OpenContext.direct();
        }
        for (CoursePorts.Binding binding : projection.sectionBindings()) {
            if (!binding.materialId().equals(materialId) || !binding.section().courseId().equals(courseId)) {
                continue;
            }
            CoursePorts.SectionContext section = binding.section();
            if ("COURSE_PAGE".equals(requestedSource)) {
                return new OpenContext("COURSE_PAGE", courseId, section.contentId(), null);
            }
            if (("SECTION_PAGE".equals(requestedSource) || "REFERENCE".equals(requestedSource))
                    && sectionId != null && sectionId.equals(section.sectionId())) {
                return new OpenContext(requestedSource, courseId, section.contentId(), sectionId);
            }
        }
        return OpenContext.direct();
    }

    private record OpenContext(String source, UUID courseId, UUID contentId, UUID sectionId) {
        static OpenContext direct() {
            return new OpenContext("DIRECT_LINK", null, null, null);
        }
    }

    private record Selection(UUID materialId, UUID versionId, MaterialFileEntity file, String source,
            UUID courseId, UUID contentId, UUID sectionId, UUID referenceId, String digest, String objectKey,
            boolean download) { }

    private MaterialFileEntity requireOpenableFile(MaterialVersionEntity version, UUID fileId, boolean lock) {
        MaterialFileEntity file = files.active(version.id(), lock).orElse(null);
        if (file == null || file.objectId() == null || file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        if (fileId != null && !file.id().equals(fileId)) {
            throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material file not found.");
        }
        return file;
    }

    private void recordFact(UUID actorId, io.github.iy88.project2.core.security.access.AccessLevel level,
            Selection selection, UUID visitId, Instant now) {
        var existing = facts.byActorAndVisit(actorId, visitId, true).orElse(null);
        if (existing == null) {
            // Serialize first opens on the feed head so the sequence matches commit order, then
            // re-check the actor/visit key inside that lock so a concurrent replay reuses the fact.
            MaterialOpenFeedHeadEntity head = feedHead.lock();
            existing = facts.byActorAndVisit(actorId, visitId, true).orElse(null);
            if (existing == null) {
                long seq = head.nextSeq();
                boolean countsAsStudent = level == io.github.iy88.project2.core.security.access.AccessLevel.STUDENT;
                UUID eventId = UUID.randomUUID();
                facts.persist(new MaterialOpenFactEntity(eventId, visitId, actorId, level.name(),
                        countsAsStudent, now, selection.materialId(), selection.versionId(), selection.file().id(),
                        selection.source(), selection.courseId(), selection.contentId(), selection.sectionId(), seq,
                        selection.digest(), selection.referenceId()));
                projectionOutbox.record(eventId, now);
                return;
            }
        }
        if (!existing.targetDigest().equals(selection.digest())
                || !Objects.equals(existing.referenceId(), selection.referenceId())) {
            throw MaterialFailure.conflict("VISIT_TARGET_CONFLICT",
                    "This visit already opened a different material.");
        }
    }

    private static boolean displayCompatible(CoursePorts.DisplayMode mode, String mediaType) {
        if (mode == null) {
            return true;
        }
        return switch (mode) {
            case IMAGE -> mediaType != null && mediaType.startsWith("image/");
            case PDF -> "application/pdf".equalsIgnoreCase(mediaType);
            case DOWNLOAD -> true;
        };
    }

    private static String digest(UUID materialId, UUID versionId, UUID fileId, String source, UUID courseId,
            UUID contentId, UUID sectionId) {
        String value = materialId + ":" + versionId + ":" + fileId + ":" + source + ":" + courseId + ":" + contentId
                + ":" + sectionId;
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
