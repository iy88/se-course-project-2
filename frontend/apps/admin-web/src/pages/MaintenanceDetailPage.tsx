import { api } from "../api";
import { NavigationIcon } from "@project2/ui/shell";
import {
  isMaintenanceUnavailableError,
  isMaintenanceUuid,
  maintenanceErrorMessage,
  type CourseMaintenanceItem,
} from "@project2/api-client/maintenance";
import { MaintenanceActionControls } from "@project2/ui/maintenance-actions";
import { MaintenanceHistoryView, MaintenanceItemFacts } from "@project2/ui/maintenance-detail";
import { Link } from "@tanstack/react-router";
import { useEffect, useState } from "react";
import {
  useMaintenanceAction,
  useMaintenanceHistory,
  useMaintenanceIdentity,
  useMaintenanceItem,
} from "../features/course-maintenance/hooks";

const historyPageSize = 20;

function MaintenanceUnavailable() {
  return (
    <div className="page-stack">
      <section className="panel">
        <h2>课程维护详情</h2>
        <div className="notice notice-error" role="alert">
          该事项已失效或你暂无访问权限
        </div>
        <div className="actions">
          <Link
            to="/notifications"
            className="navigation-icon-link button button-secondary"
            aria-label="返回站内通知"
            title="返回站内通知"
          >
            <NavigationIcon name="notifications" />
          </Link>
          <Link
            to="/maintenance"
            className="navigation-icon-link button button-secondary"
            aria-label="返回维护待办"
            title="返回维护待办"
          >
            <NavigationIcon name="tasks" />
          </Link>
        </div>
      </section>
    </div>
  );
}

function MaintenanceLoading() {
  return (
    <div className="page-stack">
      <section className="panel">
        <p role="status" className="maintenance-status">
          正在加载维护事项…
        </p>
      </section>
    </div>
  );
}

function MaintenanceLoadError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div className="page-stack">
      <section className="panel">
        <h2>课程维护详情</h2>
        <div className="notice notice-error" role="alert">
          {maintenanceErrorMessage(error, "维护事项加载失败，请重试。")}
        </div>
        <div className="actions">
          <button type="button" className="button" onClick={onRetry}>
            重试
          </button>
          <Link
            to="/notifications"
            className="navigation-icon-link button button-secondary"
            aria-label="返回站内通知"
            title="返回站内通知"
          >
            <NavigationIcon name="notifications" />
          </Link>
        </div>
      </section>
    </div>
  );
}

function MaintenanceDetailContent({
  value,
  transferId,
  action,
  history,
  historyPage,
  onHistoryPageChange,
}: {
  value: CourseMaintenanceItem;
  transferId?: string;
  action: ReturnType<typeof useMaintenanceAction>;
  history: ReturnType<typeof useMaintenanceHistory>;
  historyPage: number;
  onHistoryPageChange: (page: number) => void;
}) {
  const transferScoped = transferId !== undefined;
  return (
    <div className="page-stack">
      <section className="panel">
        <div className="panel-heading">
          <h2>课程维护详情</h2>
          <div className="actions">
            <Link
              to="/notifications"
              className="navigation-icon-link button button-secondary button-sm"
              aria-label="返回站内通知"
              title="返回站内通知"
            >
              <NavigationIcon name="notifications" />
            </Link>
            <Link
              to="/maintenance"
              className="navigation-icon-link button button-secondary button-sm"
              aria-label="返回维护待办"
              title="返回维护待办"
            >
              <NavigationIcon name="tasks" />
            </Link>
          </div>
        </div>
        <p className="panel-hint">
          事项办结仅记录处理结论，课程修改仍按原有草稿、送审与发布流程进行。
        </p>
        <MaintenanceItemFacts item={value} />
        <MaintenanceActionControls
          item={value}
          transferScoped={transferScoped}
          originalTransferId={transferId}
          targets={{ searchTeachers: api.adminAccounts.searchTeachers }}
          describeError={(failure) => maintenanceErrorMessage(failure)}
          onAction={async (body, idempotencyKey) => {
            await action.mutateAsync({ itemId: value.itemId, body, idempotencyKey });
          }}
        />
        <MaintenanceHistoryView
          events={history.data?.items ?? []}
          page={history.data?.page ?? historyPage}
          size={history.data?.size ?? historyPageSize}
          total={history.data?.total ?? 0}
          loading={history.isPending}
          errorMessage={
            history.isError
              ? maintenanceErrorMessage(history.error, "处理历史加载失败，请重试。")
              : undefined
          }
          onRetry={() => void history.refetch()}
          onPageChange={onHistoryPageChange}
        />
      </section>
    </div>
  );
}

export function MaintenanceDetailPage({
  itemId,
  transferId,
}: {
  itemId: string;
  transferId?: string;
}) {
  const identity = useMaintenanceIdentity();
  const validId = isMaintenanceUuid(itemId);
  const item = useMaintenanceItem(identity, validId ? itemId : "");
  const action = useMaintenanceAction(identity);
  const [historyPage, setHistoryPage] = useState(1);
  const history = useMaintenanceHistory(
    identity,
    validId ? itemId : "",
    historyPage,
    historyPageSize,
  );

  useEffect(() => {
    setHistoryPage(1);
  }, [itemId]);

  if (!validId) return <MaintenanceUnavailable />;
  if (item.isPending) return <MaintenanceLoading />;
  if (item.isError && isMaintenanceUnavailableError(item.error)) {
    return <MaintenanceUnavailable />;
  }
  if (item.isError) {
    return <MaintenanceLoadError error={item.error} onRetry={() => void item.refetch()} />;
  }
  const value = item.data;
  if (!value) return <MaintenanceUnavailable />;
  return (
    <MaintenanceDetailContent
      value={value}
      transferId={transferId}
      action={action}
      history={history}
      historyPage={historyPage}
      onHistoryPageChange={setHistoryPage}
    />
  );
}
