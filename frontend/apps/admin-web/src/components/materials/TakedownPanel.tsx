import type { MaterialWorkbenchRow } from "@project2/api-client/material";
import { LoadingScreen } from "../StatusPanel";
import { useMaterialManagement } from "../../hooks/use-materials";
import { apiErrorMessage } from "../../messages";
import type { MaterialSearch } from "../../material-search";
import {
  TakedownCreatePanel,
  TakedownDecisionActions,
  TakedownSelection,
  TakedownSummary,
} from "./takedown-parts";
import { useTakedownImpact } from "./use-takedown";

export function TakedownPanel({
  rows,
  materialId,
  onNavigate,
}: {
  rows: MaterialWorkbenchRow[];
  materialId?: string;
  onNavigate: (next: Partial<MaterialSearch>) => void;
}) {
  const management = useMaterialManagement(materialId);
  const request = management.data?.openTakedownRequest ?? null;
  const open = request !== null && request.status === "OPEN";
  const state = useTakedownImpact(materialId, request);

  function selectMaterial(next: string | undefined) {
    state.reset();
    onNavigate({ material: next });
  }

  return (
    <section className="panel" aria-labelledby="material-takedown-title">
      <TakedownSelection rows={rows} materialId={materialId} onSelect={selectMaterial} />
      {materialId !== undefined && management.isPending ? (
        <LoadingScreen label="正在加载撤下状态…" />
      ) : null}
      {management.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(management.error, "撤下状态加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void management.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {materialId !== undefined && management.data && request === null ? (
        <TakedownCreatePanel key={materialId} materialId={materialId} onCreated={state.acceptNew} />
      ) : null}
      {request !== null && materialId !== undefined ? (
        <>
          <TakedownSummary key={`summary-${materialId}`} request={request} state={state} />
          {open ? (
            <TakedownDecisionActions
              key={`actions-${materialId}`}
              requestId={request.requestId}
              state={state}
            />
          ) : null}
        </>
      ) : null}
    </section>
  );
}
