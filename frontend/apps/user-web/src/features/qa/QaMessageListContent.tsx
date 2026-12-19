import { useMemo, type RefObject } from "react";
import type { QaComponents } from "./component-types";
import { QaArchivedBanner, QaLoadError, QaWelcome } from "./QaMessageStates";
import { QaVirtualMessages } from "./QaVirtualMessages";
import type {
  QaAssistantMessage,
  QaSessionSnapshot,
  QaSiblingNavigation,
  QaUserMessage,
} from "./types";

export type QaMessageListContentProps = {
  scrollRef?: RefObject<HTMLDivElement | null>;
  snapshot: QaSessionSnapshot | null;
  loadingSession: boolean;
  loadError: unknown;
  generating: boolean;
  busy?: boolean;
  answerNotices: Record<string, { message?: string; retryable?: boolean }>;
  activeSessionId: string | null;
  onReload: () => void;
  onCitationSelect: (citationId: string, answerVersionId: string) => void;
  onEdit: (message: QaUserMessage) => void;
  onDelete: (message: QaUserMessage) => void;
  onRegenerate: (message: QaAssistantMessage) => void;
  onFeedback: (targetType: "answer" | "citation", targetId: string) => void;
  onActivateAnswer: (answerVersionId: string) => void;
  onCopy: (message: QaAssistantMessage) => void;
  components: QaComponents;
};

function useSiblingMap(snapshot: QaSessionSnapshot | null) {
  return useMemo(() => {
    const map = new Map<string, QaSiblingNavigation>();
    for (const sibling of snapshot?.siblings ?? []) map.set(sibling.messageId, sibling);
    return map;
  }, [snapshot]);
}

function QaMessageState({
  snapshot,
  loadingSession,
  loadError,
  onReload,
}: {
  snapshot: QaSessionSnapshot | null;
  loadingSession: boolean;
  loadError: unknown;
  onReload: () => void;
}) {
  if (loadingSession) {
    return (
      <div className="qa-center-status" role="status">
        正在加载会话…
      </div>
    );
  }
  if (!snapshot && Boolean(loadError)) return <QaLoadError error={loadError} onReload={onReload} />;
  if (!snapshot) return <QaWelcome emptySession={false} />;
  if (snapshot.archivedAt !== null && snapshot.archivedAt !== undefined) {
    return <QaArchivedBanner snapshot={snapshot} />;
  }
  if (snapshot.messages.length === 0) return <QaWelcome emptySession />;
  return null;
}

type FeedProps = Pick<
  QaMessageListContentProps,
  | "scrollRef"
  | "snapshot"
  | "activeSessionId"
  | "generating"
  | "busy"
  | "answerNotices"
  | "onCitationSelect"
  | "onEdit"
  | "onDelete"
  | "onRegenerate"
  | "onFeedback"
  | "onActivateAnswer"
  | "onCopy"
> & {
  siblings: Map<string, QaSiblingNavigation>;
  components: NonNullable<NonNullable<QaMessageListContentProps["components"]>>;
  archived: boolean;
};

function QaMessageFeed({
  scrollRef,
  snapshot,
  activeSessionId,
  generating,
  busy,
  answerNotices,
  siblings,
  onCitationSelect,
  onEdit,
  onDelete,
  onRegenerate,
  onFeedback,
  onActivateAnswer,
  onCopy,
  components,
  archived,
}: FeedProps) {
  if (!snapshot || !scrollRef) return null;
  const messageComponents = {
    AttachmentCard: components.AttachmentCard,
    CitationMark: components.CitationMark,
  };
  return (
    <>
      {snapshot.messages.length > 0 ? (
        <QaVirtualMessages
          scrollRef={scrollRef}
          messages={snapshot.messages}
          sessionId={activeSessionId}
          archived={archived}
          busy={busy ?? generating}
          answerNotices={answerNotices}
          siblings={siblings}
          citations={snapshot.sourceSummaries}
          components={messageComponents}
          onCitationSelect={onCitationSelect}
          onEdit={onEdit}
          onDelete={onDelete}
          onRegenerate={onRegenerate}
          onFeedback={onFeedback}
          onActivateAnswer={onActivateAnswer}
          onCopy={onCopy}
        />
      ) : null}
      {generating ? (
        <p className="qa-generation-status" role="status">
          正在生成回答…
        </p>
      ) : null}
    </>
  );
}

export function QaMessageListContent({
  scrollRef,
  snapshot,
  loadingSession,
  loadError,
  generating,
  busy,
  answerNotices,
  activeSessionId,
  onReload,
  onCitationSelect,
  onEdit,
  onDelete,
  onRegenerate,
  onFeedback,
  onActivateAnswer,
  onCopy,
  components,
}: QaMessageListContentProps) {
  const siblingsByMessage = useSiblingMap(snapshot);
  const archived = snapshot?.archivedAt !== null && snapshot?.archivedAt !== undefined;
  return (
    <div className="qa-message-list" aria-live="polite">
      <QaMessageState
        snapshot={snapshot}
        loadingSession={loadingSession}
        loadError={loadError}
        onReload={onReload}
      />
      <QaMessageFeed
        scrollRef={scrollRef}
        snapshot={snapshot}
        activeSessionId={activeSessionId}
        generating={generating}
        busy={busy}
        answerNotices={answerNotices}
        siblings={siblingsByMessage}
        onCitationSelect={onCitationSelect}
        onEdit={onEdit}
        onDelete={onDelete}
        onRegenerate={onRegenerate}
        onFeedback={onFeedback}
        onActivateAnswer={onActivateAnswer}
        onCopy={onCopy}
        components={components}
        archived={archived}
      />
    </div>
  );
}
