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
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Authorized opening of a material. A successful open signs the current confirmed original, commits
 * exactly one material open fact and only then returns the redirect target.
 */
@Service
public class MaterialAccess {
    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialOpenFactRepository facts;
    private final MaterialOpenFeedHeadRepository feedHead;
    private final MaterialUploads uploads;
    private final ObjectProvider<CoursePorts> courses;

    public MaterialAccess(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialOpenFactRepository facts,
            MaterialOpenFeedHeadRepository feedHead, MaterialUploads uploads,
            ObjectProvider<CoursePorts> courses) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.facts = facts;
        this.feedHead = feedHead;
        this.uploads = uploads;
        this.courses = courses;
    }

    /**
     * Direct material link. The optional source context is kept only when the course slice confirms
     * a current published binding; otherwise the fact records a direct link with no course context.
     */
    @Transactional
    public String open(UUID actorId, io.github.iy88.project2.core.security.access.AccessLevel level,
            UUID materialId, UUID versionId, UUID fileId, String source, UUID courseId, UUID sectionId,
            UUID visitId, Instant now) {
        MaterialEntity material = materials.find(materialId, false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        MaterialVersionEntity version = resolveVersion(material, versionId);
        CoursePorts.ActiveProjection projection = requirePubliclyBound(materialId);
        MaterialFileEntity file = requireOpenableFile(version, fileId);
        OpenContext context = resolveContext(projection, materialId, source, courseId, sectionId);
        String digest = digest(materialId, version.id(), file.id(), context.source(), context.courseId(),
                context.contentId(), context.sectionId());
        return signAndRecord(actorId, level, materialId, version.id(), file, context.source(),
                context.courseId(), context.contentId(), context.sectionId(), visitId, digest, now);
    }

    /** Verified published section reference; the course context comes from the course slice. */
    @Transactional
    public String openReference(UUID actorId, io.github.iy88.project2.core.security.access.AccessLevel level,
            UUID courseId, UUID contentId, UUID sectionId, UUID referenceId, UUID visitId, Instant now) {
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw MaterialFailure.unavailable("Course references are temporarily unavailable.");
        }
        CoursePorts.SectionReference reference = ports.resolveReference(new CoursePorts.Subject(actorId),
                new CoursePorts.SectionContext(courseId, contentId, sectionId), referenceId);
        MaterialEntity material = materials.find(reference.binding().materialId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        MaterialVersionEntity version = resolveVersion(material, null);
        requirePubliclyBound(material.id());
        MaterialFileEntity file = files.require(reference.logicalFileId(), false);
        if (!file.versionId().equals(version.id())) {
            throw MaterialFailure.conflict("MATERIAL_VERSION_SUPERSEDED", "The referenced material changed.");
        }
        if (file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        if (!displayCompatible(reference.displayMode(), file.mediaType())) {
            throw MaterialFailure.conflict("MATERIAL_NOT_OPENABLE", "The material cannot be displayed here.");
        }
        UUID content = reference.binding().section().contentId();
        String digest = digest(material.id(), version.id(), file.id(), "REFERENCE", courseId, content, sectionId);
        return signAndRecord(actorId, level, material.id(), version.id(), file, "REFERENCE", courseId,
                content, sectionId, visitId, digest, now);
    }

    /** Draft preview never records a visit fact and never falls back to the published version. */
    @Transactional(readOnly = true)
    public String previewDraftReference(UUID actorId, boolean admin, UUID courseId, UUID contentId,
            long draftRevision, UUID sectionId, UUID referenceId, Instant now) {
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw MaterialFailure.unavailable("Course references are temporarily unavailable.");
        }
        CoursePorts.SectionReference reference = ports.resolveDraftReference(new CoursePorts.Subject(actorId),
                new CoursePorts.DraftAccessContext(courseId, contentId, draftRevision), sectionId, referenceId);
        MaterialEntity material = materials.find(reference.binding().materialId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        if (!admin && !material.currentMaintainerId().equals(actorId)) {
            throw MaterialFailure.forbidden("MATERIAL_NOT_MAINTAINED", "You do not maintain this material.");
        }
        MaterialFileEntity file = files.require(reference.logicalFileId(), false);
        MaterialVersionEntity owner = versions.find(file.versionId(), false).orElse(null);
        if (owner == null || !owner.materialId().equals(material.id())) {
            throw MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found.");
        }
        if (file.uploadState() != MaterialUploadState.CONFIRMED || file.objectId() == null) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "The file is not confirmed.");
        }
        return uploads.signConfirmed(file.objectId(), now);
    }

    private MaterialVersionEntity resolveVersion(MaterialEntity material, UUID versionId) {
        MaterialVersionEntity version = versionId == null
                ? versions.available(material.id(), false).orElse(null)
                : versions.find(versionId, false).orElse(null);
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
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw MaterialFailure.unavailable("Course bindings are temporarily unavailable.");
        }
        CoursePorts.ActiveProjection projection = ports.activeProjection(List.of(), List.of(materialId));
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

    private MaterialFileEntity requireOpenableFile(MaterialVersionEntity version, UUID fileId) {
        MaterialFileEntity file = files.active(version.id(), false).orElse(null);
        if (file == null || file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        if (fileId != null && !file.id().equals(fileId)) {
            throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material file not found.");
        }
        return file;
    }

    private String signAndRecord(UUID actorId, io.github.iy88.project2.core.security.access.AccessLevel level,
            UUID materialId, UUID versionId, MaterialFileEntity file,
            String source, UUID courseId, UUID contentId, UUID sectionId, UUID requestedVisit, String digest,
            Instant now) {
        UUID visitId = requestedVisit == null ? UUID.randomUUID() : requestedVisit;
        var existing = facts.byActorAndVisit(actorId, visitId, true).orElse(null);
        if (existing == null) {
            // Serialize first opens on the feed head so the sequence matches commit order, then
            // re-check the actor/visit key inside that lock so a concurrent replay reuses the fact.
            MaterialOpenFeedHeadEntity head = feedHead.lock();
            existing = facts.byActorAndVisit(actorId, visitId, true).orElse(null);
            if (existing == null) {
                long seq = head.nextSeq();
                boolean countsAsStudent = level == io.github.iy88.project2.core.security.access.AccessLevel.STUDENT;
                facts.persist(new MaterialOpenFactEntity(UUID.randomUUID(), visitId, actorId, level.name(),
                        countsAsStudent, now, materialId, versionId, file.id(), source, courseId, contentId,
                        sectionId, seq, digest));
                return uploads.signConfirmed(file.objectId(), now);
            }
        }
        if (!existing.targetDigest().equals(digest)) {
            throw MaterialFailure.conflict("VISIT_TARGET_CONFLICT",
                    "This visit already opened a different material.");
        }
        return uploads.signConfirmed(file.objectId(), now);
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
        String value = materialId + ":" + versionId + ":" + fileId + ":" + source + ":" + courseId + ":"
                + contentId + ":" + sectionId;
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
