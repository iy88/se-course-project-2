import { useState, useRef, useEffect, type ReactNode } from "react";
import { useNavigate, useSearch } from "@tanstack/react-router";

import { ReviewQueuePanel } from "../components/materials/ReviewQueuePanel";
import { TakedownPanel } from "../components/materials/TakedownPanel";
import { UploadPanel } from "../components/materials/UploadPanel";
import { WorkbenchPanel } from "../components/materials/WorkbenchPanel";
import { useManagedMaterials, useMaterialManagement } from "../hooks/use-materials";
import { parseMaterialSearch, type MaterialSearch, type MaterialSection } from "../material-search";

export function MaterialDialog({
  name,
  onClose,
  children,
}: {
  name: string;
  onClose: () => void;
  children: ReactNode;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog
      ref={ref}
      className="material-dialog"
      aria-label={name}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
    >
      <div className="panel-heading">
        <strong>{name}</strong>
        <button type="button" className="button button-secondary button-sm" onClick={onClose}>
          关闭
        </button>
      </div>
      {children}
    </dialog>
  );
}

/**
 * Serializes the workbench state for the address. Absent values stay undefined so the router drops
 * them, which keeps a copied address to the filters the operator actually selected.
 */
export function toSearch(search: MaterialSearch) {
  return {
    section: search.section === "workbench" ? undefined : search.section,
    page: search.page,
    size: search.size,
    keyword: search.keyword,
    versionStatus: search.versionStatus,
    material: search.material,
    queuePage: search.queuePage === 1 ? undefined : search.queuePage,
  };
}

function MaterialTabs({
  section,
  onSelect,
}: {
  section: MaterialSection;
  onSelect: (next: MaterialSection) => void;
}) {
  return (
    <div className="tab-bar" role="tablist" aria-label="资料管理">
      {(["review", "workbench"] as const).map((value) => (
        <button
          key={value}
          type="button"
          className={value === section ? "tab-button is-active" : "tab-button"}
          role="tab"
          aria-selected={value === section}
          onClick={() => onSelect(value)}
        >
          {value === "review" ? "待审" : "资料列表"}
        </button>
      ))}
    </div>
  );
}

function useLegacyMaterialRedirect(search: MaterialSearch) {
  const navigate = useNavigate();
  useEffect(() => {
    if (search.material && search.section === "workbench") {
      void navigate({
        to: "/materials/$materialId",
        params: { materialId: search.material },
        replace: true,
        search: toSearch({ ...search, material: undefined }),
      });
    }
  }, [
    navigate,
    search.material,
    search.section,
    search.page,
    search.size,
    search.keyword,
    search.versionStatus,
    search.queuePage,
  ]);
}

/**
 * Material lifecycle management. The guarded `/materials` route injects this page without props and
 * without a search schema, so the address is parsed here and the request parameters are derived
 * from it.
 */
export function MaterialsPage() {
  const raw: Record<string, unknown> = useSearch({ strict: false });
  const search = parseMaterialSearch(raw);
  const navigate = useNavigate();
  const [revision, setRevision] = useState(0);
  const filters = {
    page: search.page,
    size: search.size,
    keyword: search.keyword,
    versionStatus: search.versionStatus,
  };
  const needsRows = search.section !== "review";
  const workbench = useManagedMaterials(filters, revision, needsRows);
  const management = useMaterialManagement(search.material, needsRows);
  const selected = workbench.data?.items.find((row) => row.materialId === search.material);
  const uploading = search.section === "upload";

  const go = (next: Partial<MaterialSearch>) => {
    void navigate({
      to: "/materials",
      resetScroll: !next.material && next.section !== "upload",
      search: toSearch({ ...search, ...next }),
    });
  };
  const close = () =>
    void navigate({
      to: "/materials",
      replace: true,
      resetScroll: false,
      search: toSearch({ ...search, section: "workbench", material: undefined }),
    });
  useLegacyMaterialRedirect(search);
  return (
    <section className="page">
      <header className="page-head">
        <h1>资料管理</h1>
        <p className="lead">审核待发布的资料版本，管理资料和维护人。</p>
      </header>
      <MaterialTabs
        section={needsRows ? "workbench" : "review"}
        onSelect={(section) => go({ section, material: undefined })}
      />
      {needsRows ? (
        <section className="panel" aria-labelledby="materials-workbench-title">
          <div className="panel-heading">
            <h3 id="materials-workbench-title">资料列表</h3>
            <button
              type="button"
              className="button button-secondary"
              onClick={() => go({ section: "upload", material: undefined })}
            >
              新建资料
            </button>
          </div>
          <WorkbenchPanel
            search={search}
            query={workbench}
            onNavigate={go}
            onRefresh={() => setRevision((current) => current + 1)}
          />
        </section>
      ) : (
        <ReviewQueuePanel search={search} onNavigate={go} />
      )}
      {needsRows && ((search.material && search.section === "takedown") || uploading) ? (
        <MaterialDialog
          key={search.material ?? "new"}
          name={
            search.material
              ? (management.data?.name ?? selected?.name ?? search.material)
              : "资料上传"
          }
          onClose={close}
        >
          {uploading ? (
            <UploadPanel materialId={search.material} />
          ) : (
            search.material && (
              <TakedownPanel materialId={search.material} management={management} />
            )
          )}
        </MaterialDialog>
      ) : null}
    </section>
  );
}
