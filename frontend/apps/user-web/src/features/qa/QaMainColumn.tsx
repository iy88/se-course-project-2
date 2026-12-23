import { ThreadPrimitive } from "@assistant-ui/react";
import { QaBanners } from "./QaBanners";
import { QaComposerSlot } from "./QaComposerSlot";
import type { QaComposerProps } from "./QaComposer";
import { QaMessageArea } from "./QaMessageArea";
import type { QaMessageListContentProps } from "./QaMessageListContent";
import { QaTopbar } from "./QaTopbar";
import type { QaSessionSnapshot } from "./types";

export type QaMainColumnProps = {
  snapshot: QaSessionSnapshot | null;
  sessionTitle: string | undefined;
  newSession: boolean;
  historyCollapsed: boolean;
  onToggleHistory: () => void;
  onOpenMobileHistory: () => void;
  notice: string | null;
  actionError: string | null;
  reconnectAvailable: boolean;
  onReconnect: () => void;
  onDismissNotice: () => void;
  onDismissError: () => void;
  messageArea: QaMessageListContentProps;
  archived: boolean;
  composer: QaComposerProps;
};

export function QaMainColumn(props: QaMainColumnProps) {
  return (
    <div className={`qa-main${props.newSession ? " is-new-session" : ""}`}>
      <QaTopbar
        sessionTitle={props.sessionTitle}
        snapshot={props.snapshot}
        historyCollapsed={props.historyCollapsed}
        onToggleHistory={props.onToggleHistory}
        onOpenMobileHistory={props.onOpenMobileHistory}
      />
      <QaBanners
        notice={props.notice}
        actionError={props.actionError}
        reconnectAvailable={props.reconnectAvailable}
        onReconnect={props.onReconnect}
        onDismissNotice={props.onDismissNotice}
        onDismissError={props.onDismissError}
      />
      <ThreadPrimitive.Root className="qa-thread">
        <QaMessageArea {...props.messageArea} />
        <QaComposerSlot archived={props.archived} composerProps={props.composer} />
      </ThreadPrimitive.Root>
    </div>
  );
}
