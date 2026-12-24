import { OpenPdfButton, PdfFrame } from "@project2/ui/pdf-preview";
import { Link, useParams, useSearch } from "@tanstack/react-router";
import { NavigationIcon } from "@project2/ui/shell";
import type {
  MaterialManagementVersion,
  MaterialManagementView,
} from "@project2/api-client/material";
import { useRef, useState } from "react";
import { api } from "../api";
import {
  MaterialManagePanel,
  MaintenanceFacts,
  VersionTable,
} from "../components/materials/MaterialManagePanel";
import { TakedownPanel } from "../components/materials/TakedownPanel";
import { UploadPanel } from "../components/materials/UploadPanel";
import { LoadingScreen } from "../components/StatusPanel";
import { useMaterialManagement } from "../hooks/use-materials";
import { formatFileSize, versionStatusLabels } from "../material-labels";
import { parseMaterialSearch } from "../material-search";
import { apiErrorMessage } from "../messages";
import { MaterialDialog, toSearch } from "./MaterialsPage";

function Preview({ version }: { version: MaterialManagementVersion }) {
  const [failed, setFailed] = useState(false);
  const { file } = version;
  if (!file || file.uploadState !== "CONFIRMED")
    return <p className="panel-hint">该版本还没有已确认的文件，暂时无法预览。</p>;
  const url = api.materials.previewManagedMaterial(version.versionId, file.fileId);
  const pdf = file.mediaType === "application/pdf";
  const image = ["image/png", "image/jpeg", "image/webp"].includes(file.mediaType);
  return (
    <>
      <div className="material-file-line">
        <span>
          {file.fileName} · {formatFileSize(file.sizeBytes)}
        </span>
        {pdf ? (
          <OpenPdfButton key={url} url={url} />
        ) : (
          <a className="link-button" href={url} target="_blank" rel="noreferrer">
            在新标签页打开原件
          </a>
        )}
      </div>
      {failed ? (
        <p role="alert">文件加载失败，请尝试打开原件。</p>
      ) : image ? (
        <img
          className="material-preview"
          alt={file.fileName}
          src={url}
          onError={() => setFailed(true)}
        />
      ) : pdf ? (
        <PdfFrame
          key={url}
          className="material-preview"
          title={`第 ${version.versionNo} 版 · ${file.fileName}`}
          url={url}
        />
      ) : (
        <p className="panel-hint">此格式不支持页内预览，请打开原件查看。</p>
      )}
    </>
  );
}

function MaterialContent({ value }: { value: MaterialManagementView }) {
  const versions = [...value.versions].sort((a, b) => b.versionNo - a.versionNo);
  const latest = versions[0];
  const [selected, setSelected] = useState<string>();
  const heading = useRef<HTMLHeadingElement>(null);
  const preview = versions.find((item) => item.versionId === selected) ?? latest;
  return (
    <>
      <section className="panel" aria-label="资料信息">
        <h2>{value.name}</h2>
        <MaintenanceFacts value={value} />
      </section>
      <section className="panel">
        <div className="panel-heading">
          <h2 ref={heading} tabIndex={-1}>
            文件预览
          </h2>
          {preview && (
            <select
              aria-label="预览版本"
              value={preview.versionId}
              onChange={(event) => setSelected(event.target.value)}
            >
              {versions.map((item) => (
                <option key={item.versionId} value={item.versionId}>
                  第 {item.versionNo} 版{item === latest ? " · 最新" : ""}·{" "}
                  {item.versionId === value.currentAvailableVersionId
                    ? "当前可用"
                    : versionStatusLabels[item.status]}
                </option>
              ))}
            </select>
          )}
        </div>
        {preview ? (
          <Preview key={preview.versionId} version={preview} />
        ) : (
          <p className="panel-hint">暂无可预览的版本。</p>
        )}
      </section>
      <section className="panel">
        <h2>版本记录</h2>
        <VersionTable
          versions={versions}
          onPreview={(id) => {
            setSelected(id);
            heading.current?.focus();
            heading.current?.scrollIntoView({ block: "center" });
          }}
        />
      </section>
    </>
  );
}

const actions = ["变更维护人", "上传新版本", "撤下"] as const;

export function MaterialDetailPage() {
  const { materialId } = useParams({ from: "/materials/$materialId" });
  const search = parseMaterialSearch(useSearch({ strict: false }));
  const query = useMaterialManagement(materialId);
  const [action, setAction] = useState<(typeof actions)[number]>();
  const value = query.data;
  return (
    <section className="page material-detail">
      <header className="panel-heading">
        <div className="back-heading">
          <Link
            className="back-link"
            aria-label="返回资料列表"
            title="返回资料列表"
            to="/materials"
            search={toSearch({ ...search, section: "workbench", material: undefined })}
          >
            <NavigationIcon name="back" />
          </Link>
          <h1>资料详情</h1>
        </div>
        {value && (
          <div className="actions">
            {actions.map((item) => (
              <button
                type="button"
                key={item}
                className={
                  item === "上传新版本"
                    ? "button button-primary"
                    : item === "撤下"
                      ? "button button-danger"
                      : "button"
                }
                disabled={item === "撤下" && !value.currentAvailableVersionId}
                onClick={() => setAction(item)}
              >
                {item}
              </button>
            ))}
          </div>
        )}
      </header>
      {query.isPending ? (
        <LoadingScreen label="正在加载资料详情…" />
      ) : query.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(query.error, "资料加载失败。")}
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {value && <MaterialContent key={materialId} value={value} />}
      {action && value && (
        <MaterialDialog key={materialId} name={value.name} onClose={() => setAction(undefined)}>
          {action === "撤下" ? (
            <TakedownPanel materialId={materialId} management={query} />
          ) : action === "上传新版本" ? (
            <UploadPanel materialId={materialId} />
          ) : (
            <MaterialManagePanel value={value} />
          )}
        </MaterialDialog>
      )}
    </section>
  );
}
