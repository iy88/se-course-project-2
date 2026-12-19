import { Link } from "@tanstack/react-router";
import { historyTimeFormatter, originLabel } from "./history-utils";
import type { QaSessionListItem } from "./types";

export function HistoryItem({
  item,
  active,
  confirming,
  deleting,
  onNavigate,
  onRequestDelete,
  onCancelDelete,
  onConfirmDelete,
}: {
  item: QaSessionListItem;
  active: boolean;
  confirming: boolean;
  deleting: boolean;
  onNavigate?: () => void;
  onRequestDelete: (sessionId: string) => void;
  onCancelDelete: () => void;
  onConfirmDelete: (sessionId: string) => void;
}) {
  const title = item.title || "新会话";
  return (
    <li className={`qa-history-item${active ? " is-active" : ""}`}>
      <div className="qa-history-row">
        <Link
          to="/qa/$sessionId"
          params={{ sessionId: item.sessionId }}
          className="qa-history-link"
          aria-current={active ? "page" : undefined}
          onClick={onNavigate}
        >
          <span className="qa-history-title">{title}</span>
          <span className="qa-history-meta">
            {originLabel(item.origin)} ·{" "}
            {historyTimeFormatter.format(new Date(item.lastActivityAt))}
            {item.activeGeneration ? " · 正在生成" : ""}
            {item.archivedAt ? " · 已归档" : ""}
          </span>
        </Link>
        {confirming ? (
          <span className="qa-history-confirm">
            <button
              type="button"
              className="button button-secondary button-sm"
              disabled={deleting}
              onClick={() => onConfirmDelete(item.sessionId)}
            >
              {deleting ? "删除中…" : "确认删除"}
            </button>
            <button type="button" className="link-button" onClick={onCancelDelete}>
              取消
            </button>
          </span>
        ) : (
          <button
            type="button"
            className="link-button qa-history-delete"
            aria-label={`删除会话 ${title}`}
            onClick={() => onRequestDelete(item.sessionId)}
          >
            删除
          </button>
        )}
      </div>
    </li>
  );
}
