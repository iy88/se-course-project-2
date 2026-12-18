package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Course-side rules for freezing and presenting material candidates in a joint review. */
final class CourseJointReviewSupport extends CourseSupport {
    private static final Set<String> ACTIVE_MATERIAL_STATUSES = Set.of(
            "EDITING", "PENDING_REVIEW", "APPROVED_PENDING_PUBLICATION", "PUBLICATION_FAILED");

    CourseJointReviewSupport(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials) {
        super(repo, accountNames, materials);
    }

    List<CourseReviewMaterialEntity> freezeMaterials(Actor actor, UUID reviewRequestId, CourseContentEntity draft,
            Instant now) {
        List<UUID> materialIds = boundMaterialIds(draft.id);
        if (materialIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, MaterialPorts.DraftMaterial> states = inspected(actor, materialIds);
        List<CourseReviewMaterialEntity> attachments = new ArrayList<>();
        for (UUID materialId : materialIds) {
            MaterialPorts.DraftMaterial state = states.get(materialId);
            if (state == null) {
                throw CourseFailure.conflict("DRAFT_MATERIAL_NOT_FOUND", "A bound material is missing.",
                        Map.of("materialId", materialId));
            }
            if (requiresJointFreeze(state)) {
                attachments.add(freezeOne(actor, reviewRequestId, state, now));
            }
        }
        return attachments;
    }

    private List<UUID> boundMaterialIds(UUID contentId) {
        TreeSet<UUID> ids = new TreeSet<>();
        for (CourseBindingEntity binding : repo.bindings(contentId)) {
            ids.add(binding.materialId);
        }
        return List.copyOf(ids);
    }

    private Map<UUID, MaterialPorts.DraftMaterial> inspected(Actor actor, List<UUID> materialIds) {
        List<MaterialPorts.DraftMaterial> rows = materials.inspectDraftMaterials(actor.accountId(), actor.admin(),
                materialIds);
        Map<UUID, MaterialPorts.DraftMaterial> states = new HashMap<>();
        for (MaterialPorts.DraftMaterial row : rows == null ? List.<MaterialPorts.DraftMaterial>of() : rows) {
            states.put(row.materialId(), row);
        }
        return states;
    }

    private boolean requiresJointFreeze(MaterialPorts.DraftMaterial state) {
        String status = state.targetVersionStatus();
        if (status == null) {
            throw CourseFailure.conflict("DRAFT_MATERIAL_NOT_AVAILABLE", "A bound material has no usable version.",
                    Map.of("materialId", state.materialId()));
        }
        if ("AVAILABLE".equals(status)) {
            return false;
        }
        boolean shared = isShared(state.materialId());
        if (shared && ACTIVE_MATERIAL_STATUSES.contains(status)) {
            throw CourseFailure.conflict("SHARED_MATERIAL_UPDATE_PENDING",
                    "A shared material update must become effective before course review.",
                    Map.of("materialId", state.materialId(), "materialVersionId", state.targetVersionId(),
                            "materialVersionStatus", status));
        }
        if ("EDITING".equals(status)) {
            return true;
        }
        if (ACTIVE_MATERIAL_STATUSES.contains(status)) {
            throw CourseFailure.conflict("MATERIAL_CANDIDATE_IN_REVIEW",
                    "A referenced material candidate is already under another review.",
                    Map.of("materialId", state.materialId(), "materialVersionId", state.targetVersionId(),
                            "materialVersionStatus", status));
        }
        throw CourseFailure.conflict("DRAFT_MATERIAL_NOT_AVAILABLE", "A bound material has no usable version.",
                Map.of("materialId", state.materialId(), "materialVersionId", state.targetVersionId(),
                        "materialVersionStatus", status));
    }

    private CourseReviewMaterialEntity freezeOne(Actor actor, UUID reviewRequestId,
            MaterialPorts.DraftMaterial state, Instant now) {
        if (!actor.admin() && !state.maintainedByActor()) {
            throw CourseFailure.forbidden("MATERIAL_NOT_MAINTAINED", "You do not maintain this material.");
        }
        if (!state.bindable() || state.targetFileId() == null || !"CONFIRMED".equals(state.targetFileUploadState())) {
            throw CourseFailure.conflict("MATERIAL_FILE_NOT_CONFIRMED", "Confirm the material file first.",
                    Map.of("materialId", state.materialId(), "materialVersionId", state.targetVersionId(),
                            "materialFileId", state.targetFileId()));
        }
        var ref = new MaterialPorts.JointMaterialRef(state.materialId(), state.targetVersionId(),
                state.targetFileId());
        MaterialPorts.FrozenJointMaterial frozen = materials.freezeForJointReview(actor.accountId(), actor.admin(),
                reviewRequestId, ref, now);
        CourseReviewMaterialEntity row = new CourseReviewMaterialEntity();
        row.id = UUID.randomUUID();
        row.reviewRequestId = reviewRequestId;
        row.materialId = frozen.materialId();
        row.materialVersionId = frozen.materialVersionId();
        row.materialFileId = frozen.materialFileId();
        row.materialVersionNo = frozen.versionNo();
        row.materialName = frozen.materialName();
        row.fileName = frozen.fileName();
        row.mediaType = frozen.mediaType();
        row.sizeBytes = frozen.sizeBytes();
        row.materialUploadState = frozen.materialUploadState();
        row.materialExtractionState = frozen.materialExtractionState();
        row.createdAt = now;
        return row;
    }

    private boolean isShared(UUID materialId) {
        return repo.activeBindingCourseCount(materialId) > 1;
    }

    static List<MaterialPorts.JointMaterialRef> refs(List<CourseReviewMaterialEntity> rows) {
        return rows.stream().map(row -> new MaterialPorts.JointMaterialRef(row.materialId, row.materialVersionId,
                row.materialFileId)).toList();
    }

    List<CourseViews.FrozenReviewMaterial> attachedMaterials(UUID reviewRequestId,
            List<CourseReviewMaterialEntity> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, MaterialPorts.JointMaterialState> states = new HashMap<>();
        List<MaterialPorts.JointMaterialState> inspected = materials.inspectJointMaterials(reviewRequestId,
                refs(rows));
        for (MaterialPorts.JointMaterialState state : inspected == null
                ? List.<MaterialPorts.JointMaterialState>of() : inspected) {
            states.put(state.materialId() + ":" + state.materialVersionId(), state);
        }
        List<CourseViews.FrozenReviewMaterial> views = new ArrayList<>();
        for (CourseReviewMaterialEntity row : rows) {
            MaterialPorts.JointMaterialState state = states.get(row.materialId + ":" + row.materialVersionId);
            views.add(new CourseViews.FrozenReviewMaterial(row.materialId, row.materialVersionId, row.materialFileId,
                    row.materialName, row.materialVersionNo, row.fileName, row.mediaType, row.sizeBytes,
                    state == null ? row.materialUploadState : state.materialUploadState(),
                    state == null ? row.materialExtractionState : state.materialExtractionState(),
                    state == null ? "PENDING_REVIEW" : state.materialVersionStatus(),
                    previewPath(row.materialVersionId, row.materialFileId)));
        }
        return views;
    }

    private static String previewPath(UUID versionId, UUID fileId) {
        return "/api/v1/material-versions/" + versionId + "/preview?fileId=" + fileId;
    }

    List<CourseViews.Precheck> jointPrechecks(CourseReviewRequestEntity request,
            List<CourseReviewMaterialEntity> rows) {
        if (rows.isEmpty() || "OPEN".equals(request.status) || "APPROVED".equals(request.status)) {
            if (rows.isEmpty()) {
                return List.of();
            }
            return prechecksFor(request, rows);
        }
        return List.of();
    }

    private List<CourseViews.Precheck> prechecksFor(CourseReviewRequestEntity request,
            List<CourseReviewMaterialEntity> rows) {
        List<CourseViews.Precheck> prechecks = new ArrayList<>();
        List<MaterialPorts.JointMaterialState> inspected = materials.inspectJointMaterials(request.id,
                refs(rows));
        Map<String, MaterialPorts.JointMaterialState> states = new HashMap<>();
        for (MaterialPorts.JointMaterialState state : inspected == null
                ? List.<MaterialPorts.JointMaterialState>of() : inspected) {
            states.put(state.materialId() + ":" + state.materialVersionId(), state);
        }
        for (CourseReviewMaterialEntity row : rows) {
            MaterialPorts.JointMaterialState state = states.get(row.materialId + ":" + row.materialVersionId);
            String extraction = state == null ? row.materialExtractionState : state.materialExtractionState();
            String versionStatus = state == null ? null : state.materialVersionStatus();
            if ("OPEN".equals(request.status) && !"READY".equals(extraction)) {
                prechecks.add(new CourseViews.Precheck("MATERIAL_EXTRACTION_NOT_READY",
                        "随附资料《" + row.materialName + "》尚未完成提取，暂不能联合通过。"));
            }
            if ("PUBLICATION_FAILED".equals(versionStatus)) {
                prechecks.add(new CourseViews.Precheck("MATERIAL_PUBLICATION_FAILED",
                        "随附资料《" + row.materialName + "》索引核验失败，请在资料管理中重试发布。"));
            } else if ("PUBLICATION_INVALIDATED".equals(versionStatus)) {
                prechecks.add(new CourseViews.Precheck("MATERIAL_PUBLICATION_INVALIDATED",
                        "随附资料《" + row.materialName + "》发布候选已失效，需修改后重新送审。"));
            }
        }
        return prechecks;
    }

    String publicationProgress(CourseReviewRequestEntity request, List<CourseReviewMaterialEntity> rows) {
        if (request.publicationContentId == null) {
            return "OFFLINE".equals(request.type) && "APPROVED".equals(request.status) ? "OFFLINE" : "NOT_STARTED";
        }
        CoursePublicationEntity publication = repo.publication(request.publicationContentId).orElse(null);
        if (publication == null) {
            return "NOT_STARTED";
        }
        return switch (publication.status) {
            case "PENDING" -> anyFailedMaterial(request, rows) ? "PARTIAL_FAILURE" : "PENDING";
            case "VERIFIED" -> "PUBLISHED";
            case "FAILED" -> "FAILED";
            case "SUPERSEDED" -> "SUPERSEDED";
            case "INVALIDATED" -> "INVALIDATED";
            default -> "NOT_STARTED";
        };
    }

    private boolean anyFailedMaterial(CourseReviewRequestEntity request, List<CourseReviewMaterialEntity> rows) {
        if (rows.isEmpty()) {
            return false;
        }
        List<MaterialPorts.JointMaterialState> inspected = materials.inspectJointMaterials(request.id, refs(rows));
        if (inspected == null) {
            return false;
        }
        for (MaterialPorts.JointMaterialState state : inspected) {
            if ("PUBLICATION_FAILED".equals(state.materialVersionStatus())
                    || "PUBLICATION_INVALIDATED".equals(state.materialVersionStatus())) {
                return true;
            }
        }
        return false;
    }
}
