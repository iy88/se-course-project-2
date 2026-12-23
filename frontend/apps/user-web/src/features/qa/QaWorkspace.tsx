import { AssistantRuntimeProvider } from "@assistant-ui/react";
import { useEffect, useState } from "react";
import type { Identity } from "../../identity";
import { useQaAssistantRuntime } from "./assistant-runtime";
import type { QaComponents } from "./component-types";
import { useMyQuota } from "../account/quota";
import { useQaHistory } from "./hooks";
import { QaHistorySidebar } from "./QaHistorySidebar";
import { QaSourceProvider } from "./QaSource";
import { QaMainColumn } from "./QaMainColumn";
import type { QaCreateSessionRequest, QaSessionSnapshot } from "./types";
import { useComposerActions } from "./useComposerActions";
import { useConversationActions } from "./useConversationActions";
import { useQaGateway } from "./useQaGateway";
import { useReturnFocus } from "./useReturnFocus";
import { useWorkspaceUi } from "./useWorkspaceUi";
import { QaWorkspaceOverlays } from "./QaWorkspaceOverlays";
import { buildComposerProps, buildMessageAreaProps } from "./workspace-bindings";

export type QaWorkspaceProps = {
  identity: Identity;
  initialSessionId: string | null;
  initialOrigin?: QaCreateSessionRequest;
  sourceSectionId?: string;
  components: QaComponents;
};

function useQaWorkspaceState(
  identity: Identity,
  initialSessionId: string | null,
  initialOrigin: QaCreateSessionRequest | undefined,
) {
  const [notice, setNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const gateway = useQaGateway(identity, initialSessionId, initialOrigin, setActionError);
  const composer = useComposerActions(gateway, setActionError, setNotice);
  const actions = useConversationActions(gateway, setActionError, setNotice);
  const ui = useWorkspaceUi({
    pendingDelete: actions.pendingDelete,
    citationPanel: actions.citationPanel,
    feedbackTarget: actions.feedbackTarget,
    onCloseDelete: () => actions.setPendingDelete(null),
    onCloseFeedback: () => actions.setFeedbackTarget(null),
    onCloseCitation: () => actions.setCitationPanel(null),
    setCitationPanel: actions.setCitationPanel,
  });
  useReturnFocus(actions.citationPanel !== null);
  useReturnFocus(actions.pendingDelete !== null);
  useReturnFocus(actions.feedbackTarget !== null);
  useReturnFocus(ui.mobileHistoryOpen);
  const snapshot = gateway.snapshot;
  const generating =
    snapshot?.activeGeneration !== null && snapshot?.activeGeneration !== undefined;
  const archived = snapshot?.archivedAt !== null && snapshot?.archivedAt !== undefined;
  const loadingSession = gateway.conversation.loading && !snapshot;
  const readOnly = gateway.conversation.reconnectAvailable;
  const newSession = snapshot === null && !loadingSession && !gateway.conversation.loadError;
  const runtime = useQaAssistantRuntime({
    snapshot,
    generating,
    loadingSession,
    archived,
    readOnly,
    sending: composer.sending,
    onSubmitText: composer.submitText,
  });
  return {
    notice,
    setNotice,
    actionError,
    setActionError,
    gateway,
    composer,
    actions,
    ui,
    snapshot,
    generating,
    archived,
    loadingSession,
    readOnly,
    newSession,
    runtime,
  };
}

function usePendingTitleRefresh(
  snapshot: QaSessionSnapshot | null,
  archived: boolean,
  invalidateHistory: () => void,
) {
  const firstAnswer = snapshot?.messages[1];
  const titlePendingSince =
    firstAnswer?.role === "ASSISTANT" &&
    firstAnswer.status === "COMPLETED" &&
    !snapshot?.generatedTitle &&
    !archived
      ? firstAnswer.endedAt
      : null;
  useEffect(() => {
    if (!titlePendingSince) return;
    const age = Date.now() - Date.parse(titlePendingSince);
    const timers = [1500, 5000, 15000, 32000]
      .filter((delay) => delay > age && age >= -5000)
      .map((delay) => window.setTimeout(invalidateHistory, delay - age));
    return () => timers.forEach((timer) => window.clearTimeout(timer));
  }, [titlePendingSince, invalidateHistory]);
}

function WorkspaceQuota({
  identity,
  components,
}: Pick<QaWorkspaceProps, "identity" | "components">) {
  const quotaQuery = useMyQuota(identity);
  const QuotaIndicator = components.QuotaIndicator;

  return (
    <QuotaIndicator
      view={quotaQuery.data ?? null}
      admin={identity.accessLevel === "ADMIN"}
      loading={quotaQuery.isFetching}
      failed={quotaQuery.isError}
      onRefresh={() => void quotaQuery.refetch()}
    />
  );
}

export function QaWorkspace({
  identity,
  initialSessionId,
  initialOrigin,
  sourceSectionId,
  components,
}: QaWorkspaceProps) {
  const state = useQaWorkspaceState(identity, initialSessionId, initialOrigin);
  const {
    notice,
    setNotice,
    actionError,
    setActionError,
    gateway,
    composer,
    actions,
    ui,
    snapshot,
    generating,
    archived,
    loadingSession,
    readOnly,
    newSession,
    runtime,
  } = state;
  const history = useQaHistory(identity);
  usePendingTitleRefresh(snapshot, archived, gateway.invalidateHistory);
  const sessionTitle =
    snapshot?.generatedTitle ??
    history.data?.items.find((item) => item.sessionId === snapshot?.sessionId)?.title;
  return (
    <div
      className={`qa-workspace${ui.historyCollapsed ? " history-collapsed" : ""}${actions.citationPanel ? " has-citation" : ""}`}
    >
      {ui.isMobile && ui.mobileHistoryOpen ? (
        <button
          type="button"
          className="qa-backdrop"
          aria-label="关闭历史侧栏"
          onClick={() => ui.setMobileHistoryOpen(false)}
        />
      ) : null}
      <QaHistorySidebar
        history={history}
        identity={identity}
        currentSessionId={gateway.activeSessionId}
        mobileOpen={ui.mobileHistoryOpen}
        onCloseMobile={() => ui.setMobileHistoryOpen(false)}
        onNavigate={() => ui.setMobileHistoryOpen(false)}
        onAfterDeleteCurrent={() => gateway.navigate("/qa")}
        footer={<WorkspaceQuota identity={identity} components={components} />}
      />
      <AssistantRuntimeProvider runtime={runtime}>
        <QaSourceProvider
          identity={identity}
          entry={initialSessionId ? undefined : initialOrigin}
          sourceSectionId={sourceSectionId}
          origin={snapshot?.origin}
        >
          <QaMainColumn
            sessionTitle={sessionTitle}
            snapshot={snapshot}
            newSession={newSession}
            historyCollapsed={ui.historyCollapsed}
            onToggleHistory={() => ui.setHistoryCollapsed((value) => !value)}
            onOpenMobileHistory={ui.openMobileHistory}
            notice={notice}
            actionError={actionError}
            reconnectAvailable={readOnly}
            onReconnect={() => gateway.conversation.reload()}
            onDismissNotice={() => setNotice(null)}
            onDismissError={() => setActionError(null)}
            messageArea={buildMessageAreaProps(
              gateway,
              composer,
              actions,
              components,
              generating,
              loadingSession,
              ui.openCitation,
            )}
            archived={archived}
            composer={buildComposerProps(gateway, composer, components, generating, loadingSession)}
          />
        </QaSourceProvider>
      </AssistantRuntimeProvider>
      <QaWorkspaceOverlays
        gateway={gateway}
        actions={actions}
        composer={composer}
        ui={ui}
        components={components}
        generating={generating}
        onNotice={setNotice}
      />
    </div>
  );
}
