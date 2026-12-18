import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import type {
  MaterialManagementVersion,
  MaterialWorkbenchPage,
  MaterialWorkbenchRow,
} from "@project2/api-client/material";
import { useAction } from "@project2/account-ui";
import { Pagination } from "../Pagination";
import { EmptyState, LoadingScreen } from "../StatusPanel";
import { api } from "../../api";
import {
  materialKeys,
  useMaterialManagement,
  useMaterialReviewQueue,
} from "../../hooks/use-materials";
import { formatDateTime } from "../../labels";
import { extractionStateLabels, formatFileSize, versionStatusLabels } from "../../material-labels";
import type { MaterialSearch } from "../../material-search";
import { apiErrorMessage } from "../../messages";
import { materialSettings } from "../../../../../material-settings";
import { materialAction } from "./material-action";

function ReviewRejectForm({
  busy,
  onSubmit,
  onCancel,
}: {
  busy: boolean;
  onSubmit: (reason: string) => void;
  onCancel: () => void;
}) {
  const [reason, setReason] = useState("");
  const [problem, setProblem] = useState<string | undefined>(undefined);

  function submit() {
    if (reason.trim() === "") {
      setProblem("驳回必须填写理由。");
      return;
    }
    setProblem(undefined);
    onSubmit(reason.trim());
  }

  return (
    <div className="reject-panel">
      <label className="field field-wide">
        <span>驳回理由</span>
        <textarea rows={3} value={reason} onChange={(event) => setReason(event.target.value)} />
      </label>
      {problem ? (
        <p className="field-error" role="alert">
          {problem}
        </p>
      ) : null}
      <div className="actions">
        <button type="button" className="button button-danger" disabled={busy} onClick={submit}>
          确认驳回
        </button>
        <button type="button" className="button" disabled={busy} onClick={onCancel}>
          取消
        </button>
      </div>
    </div>
  );
}

function DecisionPanel({
  row,
  version,
  onDecided,
}: {
  row: MaterialWorkbenchRow;
  version: MaterialManagementVersion;
  onDecided: () => void;
}) {
  const client = useQueryClient();
  const action = useAction();
  const [rejecting, setRejecting] = useState(false);
  const extraction = version.file?.extractionState;

  function decide(input: { decision: "APPROVE" } | { decision: "REJECT"; reason: string }) {
    void action.run(() =>
      materialAction(async () => {
        await api.materials.decideMaterialReview(row.versionId, input);
        void client.invalidateQueries({ queryKey: materialKeys.all, refetchType: "none" });
        onDecided();
        return input.decision === "APPROVE" ? "已通过该版本。" : "已驳回该版本。";
      }),
    );
  }

  function retryExtraction() {
    void action.run(() =>
      materialAction(async () => {
        const view = await api.materials.retryMaterialExtraction(row.versionId);
        await client.invalidateQueries({ queryKey: materialKeys.all });
        // A 202 accepts a fresh attempt; a 200 reports the current extraction unchanged.
        return view.status === "READY" ? "提取已是可审核状态。" : "已受理提取重试，请稍后刷新。";
      }),
    );
  }

  return (
    <>
      <p className="panel-hint">
        {extraction ? extractionStateLabels[extraction] : "该版本还没有文件。"}
        {version.file
          ? ` · ${version.file.fileName}（${formatFileSize(version.file.sizeBytes)}）`
          : ""}
      </p>
      {version.file && version.file.uploadState === "CONFIRMED" ? (
        <div className="actions">
          <a
            className="button button-secondary"
            href={api.materials.previewManagedMaterial(version.versionId, version.file.fileId)}
            target="_blank"
            rel="noreferrer"
          >
            预览待审原件
          </a>
        </div>
      ) : null}
      {extraction === "FAILED" ? (
        <div className="actions">
          <button type="button" className="button" disabled={action.busy} onClick={retryExtraction}>
            重试提取
          </button>
        </div>
      ) : null}
      {rejecting ? (
        <ReviewRejectForm
          busy={action.busy}
          onSubmit={(reason) => decide({ decision: "REJECT", reason })}
          onCancel={() => setRejecting(false)}
        />
      ) : (
        <div className="actions">
          <button
            type="button"
            className="button button-primary"
            // Extraction must be READY; approving earlier would freeze a file without text.
            disabled={action.busy || extraction !== "READY"}
            onClick={() => decide({ decision: "APPROVE" })}
          >
            通过
          </button>
          <button
            type="button"
            className="button"
            disabled={action.busy}
            onClick={() => setRejecting(true)}
          >
            驳回
          </button>
        </div>
      )}
    </>
  );
}

function ReviewDetail({ row, onDecided }: { row: MaterialWorkbenchRow; onDecided: () => void }) {
  const management = useMaterialManagement(row.materialId);
  const version = management.data?.versions.find((item) => item.versionId === row.versionId);
  return (
    <div className="material-review-detail">
      {management.isPending ? <LoadingScreen label="正在加载待审版本…" /> : null}
      {management.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(management.error, "待审版本加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void management.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {management.data && version === undefined ? (
        <p className="panel-hint">该版本已不在资料中，请刷新队列。</p>
      ) : null}
      {management.data && version ? (
        <>
          <dl className="detail">
            <div className="detail-row">
              <dt>版本说明</dt>
              <dd>{version.versionNote}</dd>
            </div>
            <div className="detail-row">
              <dt>提交时间</dt>
              <dd>{version.submittedAt ? formatDateTime(version.submittedAt) : "—"}</dd>
            </div>
          </dl>
          <DecisionPanel row={row} version={version} onDecided={onDecided} />
        </>
      ) : null}
    </div>
  );
}

function ReviewQueueTable({
  page,
  openId,
  onToggle,
}: {
  page: MaterialWorkbenchPage;
  openId?: string;
  onToggle: (materialId: string) => void;
}) {
  return (
    <div className="table-scroll" role="region" aria-label="待审版本" tabIndex={0}>
      <table className="table">
        <thead>
          <tr>
            <th scope="col">资料名称</th>
            <th scope="col">最新版本状态</th>
            <th scope="col">更新时间</th>
            <th scope="col">操作</th>
          </tr>
        </thead>
        <tbody>
          {page.items.map((row) => (
            <tr key={row.materialId}>
              <td>{row.name}</td>
              <td>{versionStatusLabels[row.versionStatus]}</td>
              <td>{formatDateTime(row.updatedAt)}</td>
              <td>
                <button
                  type="button"
                  className="link-button"
                  onClick={() => onToggle(row.materialId)}
                >
                  {openId === row.materialId ? "收起" : "审核"}
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Administrator review of candidate versions; the queue projection lacks extraction state. */
export function ReviewQueuePanel({
  search,
  onNavigate,
}: {
  search: MaterialSearch;
  onNavigate: (next: Partial<MaterialSearch>) => void;
}) {
  const query = useMaterialReviewQueue({
    page: search.queuePage,
    size: search.size,
    keyword: search.keyword,
  });
  const [openId, setOpenId] = useState<string>();

  return (
    <section className="panel" aria-labelledby="material-review-title">
      <div className="panel-heading">
        <h3 id="material-review-title">待审版本</h3>
        <button type="button" className="link-button" onClick={() => void query.refetch()}>
          刷新队列
        </button>
      </div>
      <p className="panel-hint">只有提取完成（READY）的版本才能通过；驳回必须填写理由。</p>
      {query.isPending ? <LoadingScreen label="正在加载待审队列…" /> : null}
      {query.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(query.error, "待审队列加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {query.data && query.data.items.length === 0 ? <EmptyState>暂无待审版本。</EmptyState> : null}
      {query.data && query.data.items.length > 0 ? (
        <>
          <ReviewQueueTable
            page={query.data}
            openId={openId}
            onToggle={(materialId) => setOpenId(openId === materialId ? undefined : materialId)}
          />
          {openId
            ? (() => {
                const row = query.data.items.find((item) => item.materialId === openId);
                return row ? (
                  <ReviewDetail
                    key={row.versionId}
                    row={row}
                    onDecided={() => {
                      setOpenId(undefined);
                      void query.refetch();
                    }}
                  />
                ) : null;
              })()
            : null}
          <Pagination
            page={query.data.page}
            size={query.data.size}
            total={query.data.total}
            onPage={(next) => onNavigate({ queuePage: next })}
            sizes={materialSettings.pageSizes}
            onSize={(next) => onNavigate({ queuePage: 1, size: next })}
          />
        </>
      ) : null}
    </section>
  );
}
