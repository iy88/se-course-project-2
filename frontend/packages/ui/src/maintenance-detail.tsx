import type { ReactNode } from "react";
import {
  formatMaintenanceDateTime,
  maintenanceDispositionLabel,
  maintenanceEventActionLabel,
  maintenanceQueueStateLabel,
} from "./maintenance-labels";
import type { MaintenanceAccount, MaintenanceEvent, MaintenanceItem } from "./maintenance-types";

export function maintenanceAccountNames(
  accounts: readonly MaintenanceAccount[],
  assignee?: MaintenanceAccount | null,
): Record<string, string> {
  const names: Record<string, string> = {};
  for (const entry of accounts) {
    names[entry.accountId] = entry.displayName;
  }
  if (assignee) {
    names[assignee.accountId] = assignee.displayName;
  }
  return names;
}

function Row({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="detail-row">
      <dt>{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}

export function MaintenanceItemFacts({
  item,
  accountNames,
}: {
  item: MaintenanceItem;
  accountNames?: Readonly<Record<string, string>>;
}) {
  const transfer = item.pendingTransfer;
  const targetName = transfer
    ? (accountNames?.[transfer.targetAccountId] ?? transfer.targetAccountId)
    : undefined;
  return (
    <dl className="detail maintenance-detail">
      <Row label="课程">{item.courseName}</Row>
      <Row label="状态">{maintenanceQueueStateLabel(item)}</Row>
      <Row label="归属">{maintenanceDispositionLabel(item.disposition)}</Row>
      <Row label="当前负责人">{item.assignee?.displayName ?? "暂无负责人"}</Row>
      <Row label="修改要求">{item.requirement}</Row>
      <Row label="关联审核申请">{item.sourceReviewRequestId}</Row>
      <Row label="当前修订">{item.revision}</Row>
      <Row label="当前进展">{item.progress || "暂无进展"}</Row>
      {transfer ? (
        <Row label="待确认移交">
          移交给 {targetName}，发起于 {formatMaintenanceDateTime(transfer.requestedAt)}
          <span className="maintenance-transfer-id">（移交请求 {transfer.transferId}）</span>
        </Row>
      ) : null}
      {item.conclusion ? <Row label="办结结论">{item.conclusion}</Row> : null}
      {item.closedAt ? (
        <Row label="办结时间">{formatMaintenanceDateTime(item.closedAt)}</Row>
      ) : null}
    </dl>
  );
}

function EventItem({ event }: { event: MaintenanceEvent }) {
  const actor = event.actor?.displayName ?? (event.actorType === "SYSTEM" ? "系统" : "未知账号");
  return (
    <li className="history-timeline-entry">
      <div className="maintenance-history-heading">
        <strong>
          #{event.seq} {maintenanceEventActionLabel(event.action)}
        </strong>
        <span className="maintenance-history-meta">
          <time dateTime={event.occurredAt}>{formatMaintenanceDateTime(event.occurredAt)}</time>
          {" · "}
          {actor}
        </span>
      </div>
      {event.fromAssignee?.accountId !== event.toAssignee?.accountId ? (
        <p>
          负责人变更：{event.fromAssignee?.displayName ?? "无"} →{" "}
          {event.toAssignee?.displayName ?? "无"}
        </p>
      ) : null}
      {event.targetUser ? <p>目标账号：{event.targetUser.displayName}</p> : null}
      {event.reason ? <p>原因：{event.reason}</p> : null}
      {event.progress ? <p>进展：{event.progress}</p> : null}
      {event.conclusion ? <p>结论：{event.conclusion}</p> : null}
      {event.transferId ? (
        <p className="maintenance-history-transfer">移交请求：{event.transferId}</p>
      ) : null}
    </li>
  );
}

export function MaintenanceHistoryView({
  events,
  page,
  size,
  total,
  loading,
  errorMessage,
  onRetry,
  onPageChange,
}: {
  events: readonly MaintenanceEvent[];
  page: number;
  size: number;
  total: number;
  loading?: boolean;
  errorMessage?: string;
  onRetry?: () => void;
  onPageChange: (page: number) => void;
}) {
  const pageCount = Math.max(1, Math.ceil(total / Math.max(1, size)));
  return (
    <section className="maintenance-history" aria-labelledby="maintenance-history-heading">
      <h3 id="maintenance-history-heading">处理历史</h3>
      {loading ? (
        <p className="maintenance-status" role="status">
          正在加载处理历史…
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
      {!loading && !errorMessage && events.length === 0 ? (
        <p className="maintenance-empty">暂无处理记录。</p>
      ) : null}
      {!errorMessage && events.length > 0 ? (
        <ol className="history-timeline" role="list">
          {events.map((event) => (
            <EventItem key={event.seq} event={event} />
          ))}
        </ol>
      ) : null}
      {!loading && !errorMessage && (total > 0 || page > 1) ? (
        <nav className="maintenance-pagination" aria-label="处理历史分页">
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
      ) : null}
    </section>
  );
}
