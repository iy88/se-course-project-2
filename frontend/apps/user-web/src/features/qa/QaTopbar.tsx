import { NavigationIcon } from "@project2/ui/shell";
import { useQaSource } from "./QaSource";
import { PanelLeftIcon, PlusIcon } from "./icons";
import { QaIconButton } from "./message-components";
import type { QaSessionSnapshot } from "./types";
import type { useOlderMessages } from "./useOlderMessages";

// A deep link can open a conversation outside the loaded history pages.
function firstQuestionTitle(snapshot: QaSessionSnapshot) {
  const first = snapshot.messages.find((message) => message.role === "USER");
  if (first?.parentMessageId) return "问答";
  const text = first?.text.trim() || first?.attachments[0]?.filename || "新会话";
  return Array.from(text.replace(/\s+/gu, " ")).slice(0, 60).join("");
}

export function QaTopbar({
  snapshot,
  olderMessages,
  sessionTitle,
  historyCollapsed,
  onToggleHistory,
  onOpenMobileHistory,
}: {
  snapshot: QaSessionSnapshot | null;
  olderMessages: ReturnType<typeof useOlderMessages>;
  sessionTitle: string | undefined;
  historyCollapsed: boolean;
  onToggleHistory: () => void;
  onOpenMobileHistory: () => void;
}) {
  const source = useQaSource();
  const showTitle = snapshot && (snapshot.messages.length > 0 || snapshot.archivedAt);
  const title = showTitle ? sessionTitle?.trim() || firstQuestionTitle(snapshot) : "问答";
  const course = snapshot?.origin.titleSnapshots?.courseTitle;
  const subtitle = source
    ? [source.label, snapshot?.origin.type !== "COURSE" && course, source.title]
        .filter(Boolean)
        .join(" · ")
    : null;
  const toggleLabel = historyCollapsed ? "展开历史侧栏" : "收起历史侧栏";
  return (
    <header className="qa-topbar">
      <div className="qa-topbar-left">
        {source?.href ? (
          <a
            className="back-link qa-origin-link"
            href={source.href}
            aria-label={source.backLabel}
            title={source.backLabel}
          >
            <NavigationIcon name="back" />
          </a>
        ) : null}
        <QaIconButton
          className="qa-mobile-history-trigger"
          label="打开历史会话"
          title="打开历史会话"
          onClick={onOpenMobileHistory}
        >
          <PanelLeftIcon />
        </QaIconButton>
        <QaIconButton
          className="qa-desktop-history-toggle"
          label={toggleLabel}
          title={toggleLabel}
          onClick={onToggleHistory}
        >
          <PanelLeftIcon />
        </QaIconButton>
        <div className="qa-topbar-title">
          <div className="qa-title-row">
            <h1 title={title}>{title}</h1>
            {snapshot?.archivedAt ? (
              <span className="qa-archived-badge" role="status">
                已归档
              </span>
            ) : null}
          </div>
          {showTitle && subtitle ? (
            <p className="qa-origin-line" title={subtitle}>
              {subtitle}
            </p>
          ) : null}
        </div>
      </div>
      <TopbarActions archived={Boolean(snapshot?.archivedAt)} olderMessages={olderMessages} />
    </header>
  );
}

function TopbarActions({
  archived,
  olderMessages,
}: {
  archived: boolean;
  olderMessages: ReturnType<typeof useOlderMessages>;
}) {
  if (!archived && !olderMessages.loading && !olderMessages.failed) return null;
  return (
    <div className="qa-topbar-actions">
      {olderMessages.loading ? (
        <span className="muted" role="status">
          正在加载更早的消息…
        </span>
      ) : null}
      {olderMessages.failed ? (
        <button
          type="button"
          className="button button-sm"
          onClick={() => void olderMessages.load()}
        >
          加载失败，点击重试
        </button>
      ) : null}
      {archived ? (
        <a href="/qa" className="qa-topbar-new" aria-label="新建问答" title="新建问答">
          <PlusIcon />
          <span>新建问答</span>
        </a>
      ) : null}
    </div>
  );
}
