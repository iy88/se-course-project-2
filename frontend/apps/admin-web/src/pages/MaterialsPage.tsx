import { useState } from "react";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { MaterialManagePanel } from "../components/materials/MaterialManagePanel";
import { ReviewQueuePanel } from "../components/materials/ReviewQueuePanel";
import { TakedownPanel } from "../components/materials/TakedownPanel";
import { UploadPanel } from "../components/materials/UploadPanel";
import { WorkbenchPanel } from "../components/materials/WorkbenchPanel";
import { useManagedMaterials, useMaterialManagement } from "../hooks/use-materials";
import {
  materialSections,
  parseMaterialSearch,
  type MaterialSearch,
  type MaterialSection,
} from "../material-search";

const sectionLabels: Record<MaterialSection, string> = {
  workbench: "工作台",
  upload: "上传与版本",
  review: "审核",
  takedown: "撤下",
};

/**
 * Serializes the workbench state for the address. Absent values stay undefined so the router drops
 * them, which keeps a copied address to the filters the operator actually selected.
 */
function toSearch(search: MaterialSearch) {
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
    <nav className="material-tabs" aria-label="资料功能">
      {materialSections.map((value) => (
        <button
          key={value}
          type="button"
          className={value === section ? "material-tab is-active" : "material-tab"}
          aria-current={value === section ? "page" : undefined}
          onClick={() => onSelect(value)}
        >
          {sectionLabels[value]}
        </button>
      ))}
    </nav>
  );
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
  const management = useMaterialManagement(search.material, search.section === "workbench");
  const rows = workbench.data?.items ?? [];

  const go = (next: Partial<MaterialSearch>) =>
    void navigate({ to: "/materials", search: toSearch({ ...search, ...next }) });
  const refresh = () => {
    setRevision((current) => current + 1);
    if (search.section === "workbench" && search.material !== undefined) {
      void management.refetch();
    }
  };

  return (
    <div className="material-page">
      <section className="panel" aria-labelledby="materials-title">
        <div className="panel-heading">
          <h2 id="materials-title">资料</h2>
        </div>
        <p className="panel-hint">上传、审核与撤下资料版本；筛选条件保留在地址中。</p>
        <MaterialTabs section={search.section} onSelect={(next) => go({ section: next })} />
      </section>
      {search.section === "workbench" ? (
        <>
          <section className="panel" aria-labelledby="materials-workbench-title">
            <div className="panel-heading">
              <h3 id="materials-workbench-title">工作台</h3>
            </div>
            <WorkbenchPanel search={search} query={workbench} onNavigate={go} onRefresh={refresh} />
          </section>
          {search.material ? (
            <MaterialManagePanel materialId={search.material} query={management} onNavigate={go} />
          ) : null}
        </>
      ) : null}
      {search.section === "upload" ? (
        <UploadPanel rows={rows} materialId={search.material} onNavigate={go} />
      ) : null}
      {search.section === "review" ? <ReviewQueuePanel search={search} onNavigate={go} /> : null}
      {search.section === "takedown" ? (
        <TakedownPanel rows={rows} materialId={search.material} onNavigate={go} />
      ) : null}
    </div>
  );
}
