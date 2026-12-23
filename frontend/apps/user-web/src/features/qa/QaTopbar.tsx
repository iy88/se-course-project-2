import { NavigationIcon } from "@project2/ui/shell";
import { useQaSource } from "./QaSource";
import { PanelLeftIcon } from "./icons";
import { QaIconButton } from "./message-components";
import type { QaSessionSnapshot } from "./types";

export function QaTopbar({
  snapshot,
  historyCollapsed,
  onToggleHistory,
  onOpenMobileHistory,
}: {
  snapshot: QaSessionSnapshot | null;
  historyCollapsed: boolean;
  onToggleHistory: () => void;
  onOpenMobileHistory: () => void;
}) {
  const source = useQaSource();
  const toggleLabel = historyCollapsed ? "展开历史侧栏" : "收起历史侧栏";
  return (
    <header className="qa-topbar">
      <div className="qa-topbar-left">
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
          <h1>{snapshot && source ? source.title : "问答"}</h1>
          {snapshot && source ? (
            <p className="qa-origin-line">
              {source.label}
              {snapshot.origin.type !== "COURSE" && snapshot.origin.titleSnapshots?.courseTitle
                ? ` · ${snapshot.origin.titleSnapshots.courseTitle}`
                : null}
            </p>
          ) : null}
          {snapshot && !source ? <p className="qa-origin-line">直接提问，不限定课程</p> : null}
        </div>
      </div>
      {source?.href ? (
        <a className="qa-origin-link" href={source.href}>
          <NavigationIcon name="back" />
          {source.backLabel}
        </a>
      ) : null}
    </header>
  );
}
