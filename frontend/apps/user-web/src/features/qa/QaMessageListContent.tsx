import { useMemo } from "react";
import type { QaComponents } from "./component-types";
import { MessageRenderer } from "./MessageRenderer";
import { QaArchivedBanner, QaLoadError, QaWelcome } from "./QaMessageStates";
import type {
  QaAssistantMessage,
  QaSessionSnapshot,
  QaSiblingNavigation,
  QaUserMessage,
} from "./types";

export type QaMessageListContentProps = {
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

export function QaMessageListContent({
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
  const messageComponents = {
    AttachmentCard: components.AttachmentCard,
    CitationMark: components.CitationMark,
  };
  return (
    <div className="qa-message-list" aria-live="polite">
      {loadingSession ? (
        <div className="qa-center-status" role="status">
          正在加载会话…
        </div>
      ) : null}
      {!snapshot && Boolean(loadError) ? (
        <QaLoadError error={loadError} onReload={onReload} />
      ) : null}
      {!snapshot && !loadingSession && !loadError ? <QaWelcome emptySession={false} /> : null}
      {snapshot && archived ? <QaArchivedBanner snapshot={snapshot} /> : null}
      {snapshot && snapshot.messages.length === 0 ? <QaWelcome emptySession /> : null}
      {snapshot
        ? snapshot.messages.map((message) => (
            <div key={message.messageId} className="qa-message-slot">
              <MessageRenderer
                sessionId={activeSessionId}
                message={message}
                archived={archived}
                busy={busy ?? generating}
                siblings={siblingsByMessage.get(message.messageId)}
                answerNotice={
                  message.role === "ASSISTANT" ? answerNotices[message.messageId] : undefined
                }
                citations={snapshot.sourceSummaries}
                components={messageComponents}
                onCitationSelect={onCitationSelect}
                onEdit={message.role === "USER" ? onEdit : undefined}
                onDelete={message.role === "USER" ? onDelete : undefined}
                onRegenerate={
                  message.role === "ASSISTANT" ? (assistant) => onRegenerate(assistant) : undefined
                }
                onFeedback={onFeedback}
                onActivateAnswer={onActivateAnswer}
                onCopy={message.role === "ASSISTANT" ? (assistant) => onCopy(assistant) : undefined}
              />
            </div>
          ))
        : null}
      {snapshot && generating ? (
        <p className="qa-generation-status" role="status">
          正在生成回答…
        </p>
      ) : null}
    </div>
  );
}
