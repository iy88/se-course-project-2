import { AccountPicker } from "@project2/ui/account-picker";
import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import type {
  MaterialManagementVersion,
  MaterialManagementView,
} from "@project2/api-client/material";
import { useAction } from "@project2/account-ui";

import { api } from "../../api";
import { materialKeys } from "../../hooks/use-materials";
import { formatDateTime } from "../../labels";
import {
  decisionLabels,
  extractionStateLabels,
  formatFileSize,
  versionStatusLabels,
} from "../../material-labels";

import { materialAction } from "./material-action";

export function MaintenanceFacts({ value }: { value: MaterialManagementView }) {
  const available = value.versions.find(
    (item) => item.versionId === value.currentAvailableVersionId,
  );
  return (
    <dl className="material-facts">
      <div>
        <dt>当前维护人</dt>
        <dd>{value.maintainer ? value.maintainer.displayName : "未指定"}</dd>
      </div>
      <div>
        <dt>新绑定限制</dt>
        <dd>{value.restrictNewBinding ? "已限制新增课程绑定" : "未限制"}</dd>
      </div>
      <div>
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
        if (!accountId) {
          throw new Error("请选择新维护人。");
        }
        if (reason.trim() === "") throw new Error("请填写变更理由。");
        await api.materials.changeMaterialMaintainer(materialId, {
          accountId,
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
      <AccountPicker
        label="新维护人"
        search={api.adminAccounts.searchMaterialTeachers}
        searchAdmins={api.adminAccounts.searchAdministrators}
        value={accountId}
        onChange={setAccountId}
        disabled={action.busy}
      />
      <label className="field">
        <span>变更理由</span>
        <input value={reason} onChange={(event) => setReason(event.target.value)} />
      </label>
      <div className="actions">
        <button
          type="button"
          className="button"
          disabled={action.busy || !accountId}
          onClick={submit}
        >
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

function VersionRow({
  version,
  onPreview,
}: {
  version: MaterialManagementVersion;
  onPreview: () => void;
}) {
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
          <button type="button" className="link-button" onClick={onPreview}>
            预览
          </button>
        ) : null}
      </td>
    </tr>
  );
}

export function MaterialManagePanel({ value }: { value: MaterialManagementView }) {
  const { materialId } = value;
  return (
    <section className="panel material-manage" aria-labelledby="material-manage-title">
      <h3 id="material-manage-title">变更维护人</h3>
      <MaintainerForm key={materialId} materialId={materialId} />
      <RestrictionForm materialId={materialId} restrictNewBinding={value.restrictNewBinding} />
    </section>
  );
}

export function VersionTable({
  versions,
  onPreview,
}: {
  versions: MaterialManagementVersion[];
  onPreview: (id: string) => void;
}) {
  return (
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
          {versions.map((version) => (
            <VersionRow
              key={version.versionId}
              version={version}
              onPreview={() => onPreview(version.versionId)}
            />
          ))}
          {versions.length === 0 ? (
            <tr>
              <td colSpan={8}>该资料还没有版本。</td>
            </tr>
          ) : null}
        </tbody>
      </table>
    </div>
  );
}
