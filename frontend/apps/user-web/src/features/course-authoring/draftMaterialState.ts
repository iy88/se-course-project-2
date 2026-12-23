import type { CourseDraftMaterialView, CourseDraftView } from "./api";

const activeTargetVersionStatuses = new Set([
  "EDITING",
  "PENDING_REVIEW",
  "APPROVED_PENDING_PUBLICATION",
  "PUBLICATION_FAILED",
]);

export type DraftMaterialReviewGroup = "joint" | "submitted" | "reused" | "blocked";

function targetVersionLabel(material: CourseDraftMaterialView): string {
  return material.targetVersionNo === null
    ? `资料《${material.materialName}》`
    : `资料《${material.materialName}》第 ${material.targetVersionNo} 版`;
}

function editingBlockReason(material: CourseDraftMaterialView): string | null {
  if (!material.maintainedByActor) {
    return `资料《${material.materialName}》由其他维护人更新，暂不能随课程联合送审。`;
  }
  if (material.targetFileUploadState !== "CONFIRMED") {
    return `资料《${material.materialName}》的文件尚未完成上传确认，暂不能随课程联合送审。`;
  }
  if (!material.bindable || !material.targetVersionId || !material.targetFileId) {
    return `资料《${material.materialName}》当前没有可用的已确认文件，暂不能随课程联合送审。`;
  }
  return null;
}

/** Mirrors the server joint-review prerequisites so blockers match submit-time rejections. */
export function draftMaterialBlockReason(material: CourseDraftMaterialView): string | null {
  const status = material.targetVersionStatus;
  if (material.inCurrentReview) return null;
  if (status === "AVAILABLE") {
    return null;
  }
  if (
    material.waitingForTargetVersion ||
    (material.shared && status !== null && activeTargetVersionStatuses.has(status))
  ) {
    return `共享${targetVersionLabel(material)}正在等待生效，需先走独立审核或发布，暂不能提交课程审核。`;
  }
  if (status === "EDITING") {
    return editingBlockReason(material);
  }
  if (
    status === "PENDING_REVIEW" ||
    status === "APPROVED_PENDING_PUBLICATION" ||
    status === "PUBLICATION_FAILED"
  ) {
    return `资料《${material.materialName}》的候选已被另一审核流程占用，暂不能随课程联合送审。`;
  }
  return `资料《${material.materialName}》当前不可用于送审。`;
}

export function draftMaterialReviewGroup(
  material: CourseDraftMaterialView,
): DraftMaterialReviewGroup {
  if (material.inCurrentReview) return "submitted";
  if (draftMaterialBlockReason(material) !== null) {
    return "blocked";
  }
  return material.targetVersionStatus === "AVAILABLE" ? "reused" : "joint";
}

export function groupDraftMaterials(materials: readonly CourseDraftMaterialView[]) {
  const groups: Record<DraftMaterialReviewGroup, CourseDraftMaterialView[]> = {
    joint: [],
    submitted: [],
    reused: [],
    blocked: [],
  };
  for (const material of materials) {
    groups[draftMaterialReviewGroup(material)].push(material);
  }
  return groups;
}

export function draftMaterialSubmitState(draft: CourseDraftView): {
  blockedReason: string | null;
  joint: boolean;
} {
  const materials = draft.materials ?? [];
  return {
    blockedReason:
      materials.map(draftMaterialBlockReason).find((reason) => reason !== null) ?? null,
    joint: materials.some((material) => draftMaterialReviewGroup(material) === "joint"),
  };
}
