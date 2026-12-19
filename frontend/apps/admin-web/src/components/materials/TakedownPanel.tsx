import { LoadingScreen } from "../StatusPanel";
import type { useMaterialManagement } from "../../hooks/use-materials";
import { apiErrorMessage } from "../../messages";
import { TakedownCreatePanel, TakedownDecisionActions, TakedownSummary } from "./takedown-parts";
import { useTakedownImpact } from "./use-takedown";

export function TakedownPanel({
  materialId,
  management,
}: {
  materialId: string;
  management: ReturnType<typeof useMaterialManagement>;
}) {
  const request = management.data?.openTakedownRequest ?? null;
  const open = request !== null && request.status === "OPEN";
  const state = useTakedownImpact(materialId, request);

  return (
    <section className="panel" aria-labelledby="material-takedown-title">
      <h3 id="material-takedown-title">撤下</h3>
      <p className="panel-hint">
        撤下会影响已上线课程和草稿绑定。先读取并确认影响范围，再由管理员批准或驳回。
      </p>
      {management.isPending ? <LoadingScreen label="正在加载撤下状态…" /> : null}
      {management.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(management.error, "撤下状态加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void management.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {management.data && request === null ? (
        <TakedownCreatePanel key={materialId} materialId={materialId} onCreated={state.acceptNew} />
      ) : null}
      {request !== null ? (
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
