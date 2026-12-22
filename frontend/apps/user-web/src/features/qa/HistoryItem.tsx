import { historyTimeFormatter, originLabel } from "./history-utils";
import { TrashIcon } from "./icons";
import { QaIconButton } from "./message-components";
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
        <a
          href={`/qa/${item.sessionId}`}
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
        </a>
        {confirming ? (
          <span className="qa-history-confirm">
            <button
              type="button"
              className="qa-confirm-button"
              disabled={deleting}
              onClick={() => onConfirmDelete(item.sessionId)}
            >
              {deleting ? "删除中…" : "确认删除"}
            </button>
            <button type="button" className="qa-text-button" onClick={onCancelDelete}>
              取消
            </button>
          </span>
        ) : (
          <QaIconButton
            className="qa-history-delete"
            label={`删除会话 ${title}`}
            title="删除会话"
            onClick={() => onRequestDelete(item.sessionId)}
          >
            <TrashIcon />
          </QaIconButton>
        )}
      </div>
    </li>
  );
}
