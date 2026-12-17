import { NavigationIcon } from "@project2/ui/shell";
import {
  isMaintenanceUnavailableError,
  isMaintenanceUuid,
  maintenanceErrorMessage,
  type CourseMaintenanceItem,
} from "@project2/api-client/maintenance";
import { MaintenanceActionControls } from "@project2/ui/maintenance-actions";
import {
  MaintenanceHistoryView,
  MaintenanceItemFacts,
  maintenanceAccountNames,
} from "@project2/ui/maintenance-detail";
import { Link } from "@tanstack/react-router";
import { useEffect, useState } from "react";
import { canUse, type Identity } from "../identity";
import {
  useMaintenanceAction,
  useMaintenanceHistory,
  useMaintenanceIdentity,
  useMaintenanceItem,
  useMaintenanceTargets,
} from "../features/course-maintenance/hooks";

const historyPageSize = 20;

function MaintenanceUnavailable({ message }: { message: string }) {
  return (
    <section className="page">
      <header className="page-head">
        <h1>课程维护详情</h1>
      </header>
      <div className="panel">
        <div className="notice notice-error" role="alert">
          {message}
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
            to="/teacher/maintenance"
            className="navigation-icon-link button button-secondary"
            aria-label="返回维护待办"
            title="返回维护待办"
          >
            <NavigationIcon name="tasks" />
          </Link>
        </div>
      </div>
    </section>
  );
}

function MaintenanceLoading() {
  return (
    <section className="page">
      <p role="status" className="maintenance-status">
        正在加载维护事项…
      </p>
    </section>
  );
}

function MaintenanceLoadError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <section className="page">
      <div className="panel">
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
      </div>
    </section>
  );
}

function MaintenanceDetailContent({
  value,
  transferId,
  identity,
  targets,
  action,
  history,
  historyPage,
  onHistoryPageChange,
}: {
  value: CourseMaintenanceItem;
  transferId?: string;
  identity: Identity | null;
  targets: ReturnType<typeof useMaintenanceTargets>;
  action: ReturnType<typeof useMaintenanceAction>;
  history: ReturnType<typeof useMaintenanceHistory>;
  historyPage: number;
  onHistoryPageChange: (page: number) => void;
}) {
  const transferScoped = transferId !== undefined;
  const accountNames = maintenanceAccountNames(
    [...targets.teachers, ...targets.maintainers],
    value.assignee,
  );
  const canEditCourse = identity !== null && canUse(identity, "teacher");
  return (
    <section className="page">
      <header className="page-head">
        <h1>课程维护详情</h1>
        <p className="lead">事项办结仅记录处理结论，课程修改仍按原有草稿、送审与发布流程进行。</p>
      </header>
      <div className="panel">
        <div className="panel-heading">
          <h2>{value.courseName}</h2>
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
              to="/teacher/maintenance"
              className="navigation-icon-link button button-secondary button-sm"
              aria-label="返回维护待办"
              title="返回维护待办"
            >
              <NavigationIcon name="tasks" />
            </Link>
            {canEditCourse ? (
              <Link
                to="/teacher/courses/$courseId"
                params={{ courseId: value.courseId }}
                search={{ tab: "review" }}
                className="navigation-icon-link button button-sm"
                aria-label="前往课程审核与发布"
                title="前往课程审核与发布"
              >
                <NavigationIcon name="forward" />
              </Link>
            ) : null}
          </div>
        </div>
        <MaintenanceItemFacts item={value} accountNames={accountNames} />
        <MaintenanceActionControls
          item={value}
          transferScoped={transferScoped}
          originalTransferId={transferId}
          targets={targets}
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
      </div>
    </section>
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
  const targets = useMaintenanceTargets(identity, item.data);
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

  const unavailableMessage = "该事项已失效或你暂无访问权限";
  if (!validId) return <MaintenanceUnavailable message={unavailableMessage} />;
  if (item.isPending) return <MaintenanceLoading />;
  if (item.isError && isMaintenanceUnavailableError(item.error)) {
    return <MaintenanceUnavailable message={unavailableMessage} />;
  }
  if (item.isError) {
    return <MaintenanceLoadError error={item.error} onRetry={() => void item.refetch()} />;
  }
  const value = item.data;
  if (!value) return <MaintenanceUnavailable message={unavailableMessage} />;
  return (
    <MaintenanceDetailContent
      value={value}
      transferId={transferId}
      identity={identity}
      targets={targets}
      action={action}
      history={history}
      historyPage={historyPage}
      onHistoryPageChange={setHistoryPage}
    />
  );
}
