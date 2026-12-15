import { useEffect, useState } from "react";
import { useQueryClient, type UseQueryResult } from "@tanstack/react-query";
import type {
  MaterialManagementVersion,
  MaterialManagementView,
} from "@project2/api-client/material";
import { useAction } from "@project2/account-ui";
import { LoadingScreen } from "../StatusPanel";
import { api } from "../../api";
import { materialKeys } from "../../hooks/use-materials";
import { formatDateTime } from "../../labels";
import {
  decisionLabels,
  extractionStateLabels,
  formatFileSize,
  versionStatusLabels,
} from "../../material-labels";
import { apiErrorMessage } from "../../messages";
import type { MaterialSearch } from "../../material-search";
import { materialAction } from "./material-action";

const uuidPattern = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/iu;

function MaintenanceFacts({ value }: { value: MaterialManagementView }) {
  const available = value.versions.find(
    (item) => item.versionId === value.currentAvailableVersionId,
  );
  return (
    <dl className="detail">
      <div className="detail-row">
        <dt>资料名称</dt>
        <dd>{value.name}</dd>
      </div>
      <div className="detail-row">
        <dt>当前维护人</dt>
        <dd>{value.maintainer ? value.maintainer.displayName : "未指定"}</dd>
      </div>
      <div className="detail-row">
        <dt>新绑定限制</dt>
        <dd>{value.restrictNewBinding ? "已限制新增课程绑定" : "未限制"}</dd>
      </div>
      <div className="detail-row">
        <dt>当前可用版本</dt>
        <dd>{available ? `第 ${available.versionNo} 版` : "暂无"}</dd>
      </div>
    </dl>
  );
}

function MaintainerForm({ materialId }: { materialId: string }) {
  const client = useQueryClient();
  const action = useAction();
  const [accountId, setAccountId] = useState("");
  const [reason, setReason] = useState("");

  function submit() {
    void action.run(() =>
      materialAction(async () => {
        if (!uuidPattern.test(accountId.trim())) {
          throw new Error("请输入教师账号 ID（UUID）。");
        }
        if (reason.trim() === "") throw new Error("请填写变更理由。");
        await api.materials.changeMaterialMaintainer(materialId, {
          accountId: accountId.trim(),
          reason: reason.trim(),
        });
        await client.invalidateQueries({ queryKey: materialKeys.all });
        setAccountId("");
        setReason("");
        return "维护人已更新。";
      }),
    );
  }

  return (
    <div className="reject-panel">
      <label className="field">
        <span>新维护人账号 ID</span>
        <input value={accountId} onChange={(event) => setAccountId(event.target.value)} />
      </label>
      <label className="field field-wide">
        <span>变更理由</span>
        <input value={reason} onChange={(event) => setReason(event.target.value)} />
      </label>
      <div className="actions">
        <button type="button" className="button" disabled={action.busy} onClick={submit}>
          变更维护人
        </button>
      </div>
    </div>
  );
}

function RestrictionForm({
  materialId,
  restrictNewBinding,
}: {
  materialId: string;
  restrictNewBinding: boolean;
}) {
  const client = useQueryClient();
  const action = useAction();
  const [restricted, setRestricted] = useState(restrictNewBinding);
  useEffect(() => setRestricted(restrictNewBinding), [restrictNewBinding]);

  return (
    <div className="actions">
      <label className="material-checkbox">
        <input
          type="checkbox"
          checked={restricted}
          disabled={action.busy}
          onChange={(event) => setRestricted(event.target.checked)}
        />
        <span>限制新增课程绑定</span>
      </label>
      <button
        type="button"
        className="button"
        disabled={action.busy || restricted === restrictNewBinding}
        onClick={() =>
          void action.run(() =>
            materialAction(async () => {
              await api.materials.setMaterialRestriction(materialId, {
                restrictNewBinding: restricted,
              });
              await client.invalidateQueries({ queryKey: materialKeys.all });
              return "绑定限制已保存。";
            }),
          )
        }
      >
        保存限制
      </button>
    </div>
  );
}

function preview(version: MaterialManagementVersion) {
  if (!version.file) return;
  // Preview answers 302 with a signed object URL, so the browser has to follow it itself.
  window.location.assign(
    api.materials.previewManagedMaterial(version.versionId, version.file.fileId),
  );
}

function VersionRow({ version }: { version: MaterialManagementVersion }) {
  const confirmed = version.file?.uploadState === "CONFIRMED";
  return (
    <tr>
      <td>{version.versionNo}</td>
      <td>{versionStatusLabels[version.status]}</td>
      <td>
        {version.file
          ? `${version.file.fileName} · ${formatFileSize(version.file.sizeBytes)}`
          : "—"}
      </td>
      <td>{version.file ? extractionStateLabels[version.file.extractionState] : "—"}</td>
      <td>{version.submittedAt ? formatDateTime(version.submittedAt) : "—"}</td>
      <td>{version.effectiveAt ? formatDateTime(version.effectiveAt) : "—"}</td>
      <td>
        {version.review
          ? `${decisionLabels[version.review.decision]}${version.review.reason ? `：${version.review.reason}` : ""}`
          : "—"}
      </td>
      <td>
        {confirmed ? (
          <button type="button" className="link-button" onClick={() => preview(version)}>
            预览
          </button>
        ) : null}
      </td>
    </tr>
  );
}

/** Maintainer, restriction and version facts for the material selected in the workbench. */
export function MaterialManagePanel({
  materialId,
  query,
  onNavigate,
}: {
  materialId: string;
  query: UseQueryResult<MaterialManagementView>;
  onNavigate: (next: Partial<MaterialSearch>) => void;
}) {
  return (
    <section className="panel material-manage" aria-labelledby="material-manage-title">
      <div className="panel-heading">
        <h3 id="material-manage-title">资料维护</h3>
        <button
          type="button"
          className="link-button"
          onClick={() => onNavigate({ material: undefined })}
        >
          收起
        </button>
      </div>
      {query.isPending ? <LoadingScreen label="正在加载资料维护信息…" /> : null}
      {query.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(query.error, "资料维护信息加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {query.data ? (
        <>
          <MaintenanceFacts value={query.data} />
          <RestrictionForm
            materialId={materialId}
            restrictNewBinding={query.data.restrictNewBinding}
          />
          <MaintainerForm materialId={materialId} />
          <div className="table-scroll" role="region" aria-label="资料版本" tabIndex={0}>
            <table className="table">
              <thead>
                <tr>
                  <th scope="col">版本</th>
                  <th scope="col">状态</th>
                  <th scope="col">文件</th>
                  <th scope="col">提取</th>
                  <th scope="col">提交时间</th>
                  <th scope="col">生效时间</th>
                  <th scope="col">审核</th>
                  <th scope="col">操作</th>
                </tr>
              </thead>
              <tbody>
                {query.data.versions.map((version) => (
                  <VersionRow key={version.versionId} version={version} />
                ))}
                {query.data.versions.length === 0 ? (
                  <tr>
                    <td colSpan={8}>该资料还没有版本。</td>
                  </tr>
                ) : null}
              </tbody>
            </table>
          </div>
        </>
      ) : null}
    </section>
  );
}
