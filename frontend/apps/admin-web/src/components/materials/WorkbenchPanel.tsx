import { useState, type FormEvent } from "react";
import type { UseQueryResult } from "@tanstack/react-query";
import { toast } from "@project2/ui/notifications";
import type { MaterialWorkbenchPage, MaterialVersionStatus } from "@project2/api-client/material";
import { Pagination } from "../Pagination";
import { RefreshButton } from "../RefreshButton";
import { EmptyState, LoadingScreen } from "../StatusPanel";
import { materialVersionStatuses, type MaterialSearch } from "../../material-search";
import { versionStatusLabels } from "../../material-labels";
import { apiErrorMessage } from "../../messages";
import { formatDateTime } from "../../labels";
import { materialSettings } from "../../../../../material-settings";
import { api } from "../../api";

export type MaterialFilterValues = {
  keyword?: string;
  versionStatus?: MaterialVersionStatus;
};

function MaterialFilterForm({
  search,
  onApply,
  onReset,
  onRefresh,
}: {
  search: MaterialSearch;
  onApply: (values: MaterialFilterValues) => void;
  onReset: () => void;
  onRefresh: () => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const keyword = String(data.get("keyword") ?? "").trim();
    const status = String(data.get("versionStatus") ?? "");
    onApply({
      keyword: keyword === "" ? undefined : keyword,
      versionStatus: (materialVersionStatuses as readonly string[]).includes(status)
        ? (status as MaterialVersionStatus)
        : undefined,
    });
  }

  return (
    <form className="filters" key={JSON.stringify(search)} onSubmit={submit}>
      <label className="field">
        <span>资料名称或文件名</span>
        <input name="keyword" defaultValue={search.keyword ?? ""} />
      </label>
      <label className="field">
        <span>最新版本状态</span>
        <select name="versionStatus" defaultValue={search.versionStatus ?? ""}>
          <option value="">全部</option>
          {materialVersionStatuses.map((value) => (
            <option key={value} value={value}>
              {versionStatusLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <div className="filters-actions">
        <button type="submit" className="button button-primary">
          查询
        </button>
        <button type="button" className="button" onClick={onReset}>
          重置
        </button>
      </div>
      <RefreshButton onClick={onRefresh} />
    </form>
  );
}

function PublishRetryButton({ versionId }: { versionId: string }) {
  const [busy, setBusy] = useState(false);
  return (
    <button
      type="button"
      className="link-button"
      disabled={busy}
      onClick={() => {
        setBusy(true);
        // A retry only registers the attempt; the view refreshes when the operator reloads.
        void api.materials
          .retryMaterialPublication(versionId, crypto.randomUUID())
          .then(() => toast.info("已受理发布重试，稍后刷新查看结果。"))
          .catch((error: unknown) => toast.error(apiErrorMessage(error, "发布重试未受理。")))
          .finally(() => setBusy(false));
      }}
    >
      {busy ? "处理中…" : "重试发布"}
    </button>
  );
}

function WorkbenchRows({
  page,
  onNavigate,
}: {
  page: MaterialWorkbenchPage;
  onNavigate: (next: Partial<MaterialSearch>) => void;
}) {
  return (
    <tbody>
      {page.items.map((row) => (
        <tr key={row.materialId}>
          <td>
            <span className="material-name">{row.name}</span>
          </td>
          <td>{versionStatusLabels[row.versionStatus]}</td>
          <td>{row.activeVersionNo === null ? "暂无" : `第 ${row.activeVersionNo} 版`}</td>
          <td>{formatDateTime(row.updatedAt)}</td>
          <td>
            <span className="material-row-actions">
              <button
                type="button"
                className="link-button"
                onClick={() => onNavigate({ material: row.materialId })}
              >
                维护
              </button>
              <button
                type="button"
                className="link-button"
                onClick={() => onNavigate({ section: "upload", material: row.materialId })}
              >
                上传新版本
              </button>
              <button
                type="button"
                className="link-button"
                disabled={row.activeVersionId === null}
                onClick={() => onNavigate({ section: "takedown", material: row.materialId })}
              >
                撤下
              </button>
              {row.versionStatus === "APPROVED_PENDING_PUBLICATION" ? (
                <PublishRetryButton versionId={row.versionId} />
              ) : null}
            </span>
          </td>
        </tr>
      ))}
    </tbody>
  );
}

function WorkbenchTable({
  page,
  onNavigate,
}: {
  page: MaterialWorkbenchPage;
  onNavigate: (next: Partial<MaterialSearch>) => void;
}) {
  return (
    <>
      <div
        className="table-scroll"
        role="region"
        aria-labelledby="materials-table-caption"
        tabIndex={0}
      >
        <table className="table">
          <caption id="materials-table-caption" className="visually-hidden">
            资料工作台
          </caption>
          <thead>
            <tr>
              <th scope="col">资料名称</th>
              <th scope="col">最新版本状态</th>
              <th scope="col">当前可用版本</th>
              <th scope="col">更新时间</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <WorkbenchRows page={page} onNavigate={onNavigate} />
        </table>
      </div>
      <Pagination
        page={page.page}
        size={page.size}
        total={page.total}
        onPage={(next) => onNavigate({ page: next })}
        sizes={materialSettings.pageSizes}
        onSize={(next) => onNavigate({ page: 1, size: next })}
      />
    </>
  );
}

export function WorkbenchPanel({
  search,
  query,
  onNavigate,
  onRefresh,
}: {
  search: MaterialSearch;
  query: UseQueryResult<MaterialWorkbenchPage>;
  onNavigate: (next: Partial<MaterialSearch>) => void;
  onRefresh: () => void;
}) {
  return (
    <>
      <MaterialFilterForm
        search={search}
        onApply={(values) => onNavigate({ ...values, page: 1 })}
        onReset={() =>
          onNavigate({ page: 1, keyword: undefined, versionStatus: undefined, material: undefined })
        }
        onRefresh={onRefresh}
      />
      {query.isPending ? <LoadingScreen label="正在加载资料…" /> : null}
      {query.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(query.error, "资料列表加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {query.data && query.data.items.length === 0 ? (
        <EmptyState>没有符合条件的资料。</EmptyState>
      ) : null}
      {query.data && query.data.items.length > 0 ? (
        <WorkbenchTable page={query.data} onNavigate={onNavigate} />
      ) : null}
    </>
  );
}
