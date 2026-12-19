import { useId } from "react";
import { formatMaintenanceDateTime, maintenanceQueueStateLabel } from "./maintenance-labels";
import type { MaintenanceItem } from "./maintenance-types";

export type MaintenanceQueueTab = { id: string; label: string };
export type MaintenanceQueueItem = Pick<
  MaintenanceItem,
  | "itemId"
  | "courseName"
  | "requirement"
  | "status"
  | "disposition"
  | "assignee"
  | "pendingTransfer"
  | "updatedAt"
>;

function QueuePagination({
  page,
  size,
  total,
  onPageChange,
}: {
  page: number;
  size: number;
  total: number;
  onPageChange: (page: number) => void;
}) {
  const pageCount = Math.max(1, Math.ceil(total / Math.max(1, size)));
  return (
    <nav className="maintenance-pagination" aria-label="维护待办分页">
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={page <= 1}
        onClick={() => onPageChange(page - 1)}
      >
        上一页
      </button>
      <span className="maintenance-pagination-status">
        第 {page} / {pageCount} 页，共 {total} 条
      </span>
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={page >= pageCount}
        onClick={() => onPageChange(page + 1)}
      >
        下一页
      </button>
    </nav>
  );
}

function QueueTable({
  heading,
  items,
  onOpen,
}: {
  heading: string;
  items: readonly MaintenanceQueueItem[];
  onOpen: (item: MaintenanceQueueItem) => void;
}) {
  return (
    <div
      className="maintenance-table-scroll"
      role="region"
      aria-label={`${heading}列表`}
      tabIndex={0}
    >
      <table className="maintenance-table">
        <caption className="visually-hidden">{`${heading}列表`}</caption>
        <thead>
          <tr>
            <th scope="col">课程</th>
            <th scope="col">修改要求</th>
            <th scope="col">状态</th>
            <th scope="col">负责人</th>
            <th scope="col">更新时间</th>
            <th scope="col">操作</th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => (
            <tr key={item.itemId}>
              <td>{item.courseName}</td>
              <td className="maintenance-requirement-cell">{item.requirement}</td>
              <td>{maintenanceQueueStateLabel(item)}</td>
              <td>{item.assignee?.displayName ?? "暂无负责人"}</td>
              <td>{formatMaintenanceDateTime(item.updatedAt)}</td>
              <td>
                <button type="button" className="link-button" onClick={() => onOpen(item)}>
                  查看
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function QueueRefreshButton({
  refreshing,
  onRefresh,
}: {
  refreshing: boolean;
  onRefresh?: () => void;
}) {
  if (!onRefresh) return null;
  return (
    <button
      type="button"
      className="button button-secondary icon-button"
      aria-label="刷新"
      title="刷新"
      aria-busy={refreshing || undefined}
      disabled={refreshing}
      onClick={onRefresh}
    >
      <svg
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
        aria-hidden="true"
      >
        <path d="M20 11a8.1 8.1 0 0 0-15.5-3M4 4v4h4M4 13a8.1 8.1 0 0 0 15.5 3M20 20v-4h-4" />
      </svg>
    </button>
  );
}

function QueuePanelHeader({
  headingId,
  heading,
  refreshing,
  onRefresh,
}: {
  headingId: string;
  heading: string;
  refreshing: boolean;
  onRefresh?: () => void;
}) {
  return (
    <div className="panel-heading">
      <h2 id={headingId}>{heading}</h2>
      <QueueRefreshButton refreshing={refreshing} onRefresh={onRefresh} />
    </div>
  );
}

function QueueTabs({
  heading,
  tabs,
  activeTab,
  onTabChange,
}: {
  heading: string;
  tabs: readonly MaintenanceQueueTab[];
  activeTab: string;
  onTabChange: (id: string) => void;
}) {
  return (
    <div className="tab-bar" role="tablist" aria-label={heading}>
      {tabs.map((tab) => (
        <button
          key={tab.id}
          type="button"
          role="tab"
          aria-selected={activeTab === tab.id}
          className={activeTab === tab.id ? "tab-button is-active" : "tab-button"}
          onClick={() => onTabChange(tab.id)}
        >
          {tab.label}
        </button>
      ))}
    </div>
  );
}

function QueueLoadingAndError({
  loading,
  errorMessage,
  onRetry,
}: {
  loading: boolean;
  errorMessage?: string;
  onRetry?: () => void;
}) {
  return (
    <>
      {loading ? (
        <p className="maintenance-status" role="status">
          正在加载维护待办…
        </p>
      ) : null}
      {errorMessage ? (
        <div className="notice notice-error" role="alert">
          <span>{errorMessage}</span>
          {onRetry ? (
            <button type="button" className="link-button" onClick={onRetry}>
              重试
            </button>
          ) : null}
        </div>
      ) : null}
    </>
  );
}

function QueueEmptyNotice({
  loading,
  errorMessage,
  hasItems,
  emptyMessage,
}: {
  loading: boolean;
  errorMessage?: string;
  hasItems: boolean;
  emptyMessage: string;
}) {
  if (loading || errorMessage || hasItems) return null;
  return <p className="maintenance-empty">{emptyMessage}</p>;
}

function QueueTableSection({
  heading,
  items,
  errorMessage,
  onOpen,
}: {
  heading: string;
  items: readonly MaintenanceQueueItem[];
  errorMessage?: string;
  onOpen: (item: MaintenanceQueueItem) => void;
}) {
  if (errorMessage || items.length === 0) return null;
  return <QueueTable heading={heading} items={items} onOpen={onOpen} />;
}

function QueuePaginationFooter({
  loading,
  errorMessage,
  page,
  size,
  total,
  onPageChange,
}: {
  loading: boolean;
  errorMessage?: string;
  page: number;
  size: number;
  total: number;
  onPageChange: (page: number) => void;
}) {
  if (loading || errorMessage || !(total > 0 || page > 1)) return null;
  return <QueuePagination page={page} size={size} total={total} onPageChange={onPageChange} />;
}

function QueueOverflowHint({
  loading,
  errorMessage,
  page,
  pageCount,
}: {
  loading: boolean;
  errorMessage?: string;
  page: number;
  pageCount: number;
}) {
  if (loading || errorMessage || page <= pageCount) return null;
  return <p className="panel-hint">当前页已超出范围。</p>;
}

export function MaintenanceQueueView({
  heading,
  tabs,
  activeTab,
  onTabChange,
  items,
  total,
  page,
  size,
  loading = false,
  errorMessage,
  onRetry,
  refreshing = false,
  onRefresh,
  onOpen,
  onPageChange,
  emptyMessage = "当前队列暂无维护事项。",
}: {
  heading: string;
  tabs: readonly MaintenanceQueueTab[];
  activeTab: string;
  onTabChange: (id: string) => void;
  items: readonly MaintenanceQueueItem[];
  total: number;
  page: number;
  size: number;
  loading?: boolean;
  errorMessage?: string;
  onRetry?: () => void;
  refreshing?: boolean;
  onRefresh?: () => void;
  onOpen: (item: MaintenanceQueueItem) => void;
  onPageChange: (page: number) => void;
  emptyMessage?: string;
}) {
  const headingId = useId();
  const pageCount = Math.max(1, Math.ceil(total / Math.max(1, size)));
  return (
    <section className="panel" aria-labelledby={headingId}>
      <QueuePanelHeader
        headingId={headingId}
        heading={heading}
        refreshing={refreshing}
        onRefresh={onRefresh}
      />
      <QueueTabs heading={heading} tabs={tabs} activeTab={activeTab} onTabChange={onTabChange} />
      <QueueLoadingAndError loading={loading} errorMessage={errorMessage} onRetry={onRetry} />
      <QueueEmptyNotice
        loading={loading}
        errorMessage={errorMessage}
        hasItems={items.length > 0}
        emptyMessage={emptyMessage}
      />
      <QueueTableSection
        heading={heading}
        items={items}
        errorMessage={errorMessage}
        onOpen={onOpen}
      />
      <QueuePaginationFooter
        loading={loading}
        errorMessage={errorMessage}
        page={page}
        size={size}
        total={total}
        onPageChange={onPageChange}
      />
      <QueueOverflowHint
        loading={loading}
        errorMessage={errorMessage}
        page={page}
        pageCount={pageCount}
      />
    </section>
  );
}
