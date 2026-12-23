import { useState } from "react";
import { courseAuthoringApi, type CourseDraftMaterialView, type CourseDraftView } from "./api";
import { createMaterialVersionAndUpload } from "./draftMaterialUpload";
import {
  draftMaterialBlockReason,
  draftMaterialReviewGroup,
  groupDraftMaterials,
} from "./draftMaterialState";
import { courseErrorMessage } from "./messages";

export { draftMaterialBlockReason, draftMaterialSubmitState } from "./draftMaterialState";

const versionStatusLabels: Record<string, string> = {
  EDITING: "草稿中",
  PENDING_REVIEW: "待审核",
  APPROVED_PENDING_PUBLICATION: "已通过待发布",
  PUBLICATION_FAILED: "发布失败，可重试",
  PUBLICATION_INVALIDATED: "发布已失效",
  AVAILABLE: "当前可用",
  REJECTED: "已驳回",
  WITHDRAWN: "已撤回",
  SUPERSEDED: "已被替代",
  OFF_SHELF: "已撤下",
};

const uploadStateLabels: Record<string, string> = {
  ISSUED: "等待上传",
  CONFIRMED: "文件已确认",
  FAILED: "上传失败",
  REPLACED: "已替换",
  REMOVED: "已移除",
};

const extractionStateLabels: Record<string, string> = {
  WAITING: "等待提取",
  RUNNING: "正在提取",
  READY: "提取完成",
  FAILED: "提取失败",
};

function MaterialStateText({ material }: { material: CourseDraftMaterialView }) {
  return (
    <p className="muted">
      {material.targetVersionNo === null
        ? "目标版本：—"
        : `目标版本：第 ${material.targetVersionNo} 版`}
      {material.targetVersionStatus
        ? `（${versionStatusLabels[material.targetVersionStatus] ?? material.targetVersionStatus}）`
        : ""}
      {material.targetFileUploadState
        ? ` · 上传：${uploadStateLabels[material.targetFileUploadState] ?? material.targetFileUploadState}`
        : ""}
      {material.targetFileExtractionState
        ? ` · 提取：${extractionStateLabels[material.targetFileExtractionState] ?? material.targetFileExtractionState}`
        : ""}
      {material.fileName ? ` · ${material.fileName}` : ""}
    </p>
  );
}

function UpdateVersionForm({
  material,
  onDone,
  onCancel,
}: {
  material: CourseDraftMaterialView;
  onDone: (message: string) => Promise<void>;
  onCancel: () => void;
}) {
  const [versionNote, setVersionNote] = useState("");
  const [file, setFile] = useState<File | null>(null);
  const [progress, setProgress] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit() {
    if (busy) return;
    if (!file) {
      setError("请选择要上传的文件。");
      return;
    }
    setBusy(true);
    setProgress(0);
    setError("");
    try {
      await createMaterialVersionAndUpload(
        material.materialId,
        versionNote.trim(),
        file,
        setProgress,
      );
      await onDone("资料新版本已上传并确认。");
    } catch (failure) {
      setError(courseErrorMessage(failure, "资料新版本上传失败，请重试。"));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="form" aria-label={`更新资料 ${material.materialName}`}>
      <label className="field">
        <span>版本说明（可选）</span>
        <input
          value={versionNote}
          onChange={(event) => setVersionNote(event.target.value)}
          disabled={busy}
          maxLength={500}
        />
      </label>
      <label className="field">
        <span>新版本文件</span>
        <input
          type="file"
          onChange={(event) => setFile(event.currentTarget.files?.[0] ?? null)}
          disabled={busy}
        />
      </label>
      {busy ? (
        <p className="muted" role="status">
          正在上传并确认… {progress}%
        </p>
      ) : null}
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button
          type="button"
          className="button button-primary button-sm"
          disabled={busy}
          onClick={() => void submit()}
        >
          {busy ? "正在上传…" : "上传并确认新版本"}
        </button>
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={busy}
          onClick={onCancel}
        >
          取消
        </button>
      </div>
    </div>
  );
}

function DraftMaterialManageActions({
  material,
  busyId,
  updatingId,
  onStartStandalone,
  onToggleUpdate,
}: {
  material: CourseDraftMaterialView;
  busyId: string | null;
  updatingId: string | null;
  onStartStandalone: (material: CourseDraftMaterialView) => Promise<void>;
  onToggleUpdate: (materialId: string) => void;
}) {
  return (
    <div className="actions">
      {material.maintainedByActor && material.targetVersionStatus === "AVAILABLE" ? (
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={busyId !== null}
          onClick={() => onToggleUpdate(material.materialId)}
        >
          {updatingId === material.materialId ? "收起" : "上传新版本"}
        </button>
      ) : null}
      {material.maintainedByActor &&
      material.targetVersionStatus === "EDITING" &&
      material.targetFileUploadState === "CONFIRMED" &&
      material.targetVersionId ? (
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={busyId !== null || updatingId !== null}
          onClick={() => void onStartStandalone(material)}
        >
          {busyId === material.materialId ? "正在送审…" : "单独送审资料"}
        </button>
      ) : null}
    </div>
  );
}

type DraftMaterialRowProps = {
  material: CourseDraftMaterialView;
  mode: "manage" | "review";
  busyId: string | null;
  updatingId: string | null;
  onRefresh: (message: string) => Promise<void>;
  onStartStandalone: (material: CourseDraftMaterialView) => Promise<void>;
  onToggleUpdate: (materialId: string) => void;
  onCancelUpdate: () => void;
};

type DraftMaterialRowContext = Omit<DraftMaterialRowProps, "material" | "mode">;

function DraftMaterialRow({
  material,
  mode,
  busyId,
  updatingId,
  onRefresh,
  onStartStandalone,
  onToggleUpdate,
  onCancelUpdate,
}: DraftMaterialRowProps) {
  const blockReason = draftMaterialBlockReason(material);
  const reviewGroup = draftMaterialReviewGroup(material);
  return (
    <li>
      <strong>{material.materialName}</strong>
      {material.shared ? "（多课程共享）" : ""}
      <MaterialStateText material={material} />
      {material.inCurrentReview ? (
        <p className="muted">该版本已随本课程送审，正在等待审核。</p>
      ) : null}
      {blockReason ? <p className="notice">{blockReason}</p> : null}
      {mode === "review" && reviewGroup === "joint" ? (
        <p className="muted">将随课程审核联合送审该资料版本。</p>
      ) : null}
      {mode === "manage" ? (
        <DraftMaterialManageActions
          material={material}
          busyId={busyId}
          updatingId={updatingId}
          onStartStandalone={onStartStandalone}
          onToggleUpdate={onToggleUpdate}
        />
      ) : null}
      {mode === "manage" && updatingId === material.materialId ? (
        <UpdateVersionForm material={material} onDone={onRefresh} onCancel={onCancelUpdate} />
      ) : null}
    </li>
  );
}

function DraftMaterialList({
  materials,
  mode,
  context,
}: {
  materials: readonly CourseDraftMaterialView[];
  mode: "manage" | "review";
  context: DraftMaterialRowContext;
}) {
  return (
    <ul className="review-reference-list">
      {materials.map((material) => (
        <DraftMaterialRow key={material.materialId} material={material} mode={mode} {...context} />
      ))}
    </ul>
  );
}

function ReviewMaterialGroup({
  heading,
  hint,
  materials,
  context,
}: {
  heading: string;
  hint?: string;
  materials: readonly CourseDraftMaterialView[];
  context: DraftMaterialRowContext;
}) {
  return (
    <section className="review-material-group" aria-label={heading}>
      <h3>{heading}</h3>
      {hint ? <p className="muted">{hint}</p> : null}
      <DraftMaterialList materials={materials} mode="review" context={context} />
    </section>
  );
}

function ReviewMaterialGroups({
  materials,
  context,
}: {
  materials: readonly CourseDraftMaterialView[];
  context: DraftMaterialRowContext;
}) {
  const groups = groupDraftMaterials(materials);
  return (
    <>
      {groups.submitted.length > 0 ? (
        <ReviewMaterialGroup
          heading="已随本课程送审"
          materials={groups.submitted}
          context={context}
        />
      ) : null}
      {groups.joint.length > 0 ? (
        <ReviewMaterialGroup heading="本次随课程送审" materials={groups.joint} context={context} />
      ) : null}
      {groups.reused.length > 0 ? (
        <ReviewMaterialGroup
          heading="沿用已上线版本"
          hint="复用当前已上线版本，不随本次课程重新审核。"
          materials={groups.reused}
          context={context}
        />
      ) : null}
      {groups.blocked.length > 0 ? (
        <ReviewMaterialGroup
          heading="暂不能随课程送审"
          hint="以下资料存在等待或阻塞项，处理完成前暂不能提交课程审核。"
          materials={groups.blocked}
          context={context}
        />
      ) : null}
    </>
  );
}

export function DraftMaterialsPanel({
  draft,
  mode,
  onRefresh,
}: {
  draft: CourseDraftView;
  mode: "manage" | "review";
  onRefresh: () => Promise<unknown>;
}) {
  const [updatingId, setUpdatingId] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [status, setStatus] = useState("");
  const materials = draft.materials ?? [];

  async function refreshWith(message: string) {
    setStatus(message);
    setError("");
    setUpdatingId(null);
    await onRefresh();
  }

  async function submitStandalone(material: CourseDraftMaterialView) {
    if (!material.targetVersionId || busyId) return;
    setBusyId(material.materialId);
    setError("");
    setStatus("");
    try {
      await courseAuthoringApi.submitMaterialVersion(material.targetVersionId, crypto.randomUUID());
      await refreshWith(`资料《${material.materialName}》已单独送审。`);
    } catch (failure) {
      setError(courseErrorMessage(failure, "资料送审失败，请重试。"));
    } finally {
      setBusyId(null);
    }
  }

  function toggleUpdate(materialId: string) {
    setUpdatingId(updatingId === materialId ? null : materialId);
  }

  function cancelUpdate() {
    setUpdatingId(null);
  }

  const context: DraftMaterialRowContext = {
    busyId,
    updatingId,
    onRefresh: refreshWith,
    onStartStandalone: submitStandalone,
    onToggleUpdate: toggleUpdate,
    onCancelUpdate: cancelUpdate,
  };

  const heading = mode === "review" ? "随课程送审的资料版本" : "课程资料";
  return (
    <section className="review-section" aria-label={heading}>
      {mode === "manage" ? <h3>{heading}</h3> : null}
      {materials.length === 0 ? (
        <p className="muted">课程草稿尚未绑定资料。</p>
      ) : mode === "manage" ? (
        <DraftMaterialList materials={materials} mode="manage" context={context} />
      ) : (
        <ReviewMaterialGroups materials={materials} context={context} />
      )}
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      {status ? (
        <p className="notice" role="status">
          {status}
        </p>
      ) : null}
    </section>
  );
}
