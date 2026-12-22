import { useCallback, useMemo, useState, type RefObject } from "react";
import type { QaComponents } from "./component-types";
import { QaArchivedBanner, QaLoadError, QaWelcome } from "./QaMessageStates";
import {
  QaMessageViewProvider,
  type QaMessageAnswerNotice,
  type QaMessageViewValue,
} from "./QaMessageContext";
import { QaVirtualMessages } from "./QaVirtualMessages";
import type {
  QaAssistantMessage,
  QaCitationView,
  QaSessionSnapshot,
  QaSiblingNavigation,
  QaUserMessage,
} from "./types";

const EMPTY_CITATIONS: readonly QaCitationView[] = [];

export type QaMessageListContentProps = {
  scrollRef?: RefObject<HTMLDivElement | null>;
  snapshot: QaSessionSnapshot | null;
  loadingSession: boolean;
  loadError: unknown;
  generating: boolean;
  busy?: boolean;
  answerNotices: Record<string, QaMessageAnswerNotice>;
  activeSessionId: string | null;
  selectedCitationId?: string | null;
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

function buildViewValue(props: QaMessageFeedProps, archived: boolean): QaMessageViewValue {
  return {
    sessionId: props.activeSessionId,
    archived,
    busy: props.busy ?? props.generating,
    answerNotices: props.answerNotices,
    siblings: props.siblings,
    snapshot: props.snapshot,
    citations: props.snapshot?.sourceSummaries ?? EMPTY_CITATIONS,
    thinkingOpen: props.thinkingOpen,
    ...(props.onThinkingToggle ? { onThinkingToggle: props.onThinkingToggle } : {}),
    selectedCitationId: props.selectedCitationId ?? null,
    AttachmentCard: props.components.AttachmentCard,
    CitationMark: props.components.CitationMark,
    onCitationSelect: props.onCitationSelect,
    onEdit: props.onEdit,
    onDelete: props.onDelete,
    onRegenerate: props.onRegenerate,
    onFeedback: props.onFeedback,
    onActivateAnswer: props.onActivateAnswer,
    onCopy: props.onCopy,
  };
}

type QaMessageFeedProps = Pick<
  QaMessageListContentProps,
  | "scrollRef"
  | "snapshot"
  | "activeSessionId"
  | "generating"
  | "busy"
  | "answerNotices"
  | "selectedCitationId"
  | "onCitationSelect"
  | "onEdit"
  | "onDelete"
  | "onRegenerate"
  | "onFeedback"
  | "onActivateAnswer"
  | "onCopy"
> & {
  siblings: Map<string, QaSiblingNavigation>;
  thinkingOpen: Readonly<Record<string, boolean>>;
  onThinkingToggle: (messageId: string, open: boolean) => void;
  components: QaComponents;
  archived: boolean;
};

function QaMessageFeed(props: QaMessageFeedProps) {
  const { snapshot, scrollRef, generating, archived } = props;
  const view = useMemo(() => buildViewValue(props, archived), [props, archived]);
  if (!snapshot || !scrollRef) return null;
  return (
    <>
      {snapshot.messages.length > 0 ? (
        <QaMessageViewProvider value={view}>
          <QaVirtualMessages scrollRef={scrollRef} messages={snapshot.messages} />
        </QaMessageViewProvider>
      ) : null}
      {generating ? (
        <p className="qa-generation-status" role="status">
          <span className="qa-processing-dot" aria-hidden="true" />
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
  selectedCitationId,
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
  const [thinkingOpen, setThinkingOpen] = useState<Record<string, boolean>>({});
  const onThinkingToggle = useCallback((messageId: string, open: boolean) => {
    setThinkingOpen((current) => ({ ...current, [messageId]: open }));
  }, []);
  return (
    <div className="qa-message-list" aria-live="off" aria-busy={generating}>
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
        selectedCitationId={selectedCitationId}
        siblings={siblingsByMessage}
        thinkingOpen={thinkingOpen}
        onThinkingToggle={onThinkingToggle}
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
