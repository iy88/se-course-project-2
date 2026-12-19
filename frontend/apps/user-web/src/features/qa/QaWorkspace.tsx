import { useState } from "react";
import type { Identity } from "../../identity";
import type { QaComponents } from "./component-types";
import { useQaQuota } from "./hooks";
import { QaMainColumn } from "./QaMainColumn";
import { QaHistorySidebar } from "./QaHistorySidebar";
import type { QaCreateSessionRequest } from "./types";
import { useComposerActions } from "./useComposerActions";
import { useConversationActions } from "./useConversationActions";
import { useQaGateway } from "./useQaGateway";
import { useWorkspaceUi } from "./useWorkspaceUi";
import { QaWorkspaceOverlays } from "./QaWorkspaceOverlays";
import { buildComposerProps, buildMessageAreaProps } from "./workspace-bindings";

export type QaWorkspaceProps = {
  identity: Identity;
  initialSessionId: string | null;
  initialOrigin?: QaCreateSessionRequest;
  components: QaComponents;
};

export function QaWorkspace({
  identity,
  initialSessionId,
  initialOrigin,
  components,
}: QaWorkspaceProps) {
  const [notice, setNotice] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const gateway = useQaGateway(identity, initialSessionId, initialOrigin, setActionError);
  const composer = useComposerActions(gateway, setActionError, setNotice);
  const actions = useConversationActions(gateway, setActionError, setNotice);
  const quota = useQaQuota(identity);
  const ui = useWorkspaceUi({
    pendingDelete: actions.pendingDelete,
    citationPanel: actions.citationPanel,
    feedbackTarget: actions.feedbackTarget,
    onCloseDelete: () => actions.setPendingDelete(null),
    onCloseFeedback: () => actions.setFeedbackTarget(null),
    onCloseCitation: () => actions.setCitationPanel(null),
    setCitationPanel: actions.setCitationPanel,
  });
  const snapshot = gateway.snapshot;
  const generating =
    snapshot?.activeGeneration !== null && snapshot?.activeGeneration !== undefined;
  const archived = snapshot?.archivedAt !== null && snapshot?.archivedAt !== undefined;
  const loadingSession = Boolean(initialSessionId) && gateway.conversation.loading && !snapshot;
  const QuotaIndicator = components.QuotaIndicator;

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
        identity={identity}
        currentSessionId={gateway.activeSessionId}
        mobileOpen={ui.mobileHistoryOpen}
        onCloseMobile={() => ui.setMobileHistoryOpen(false)}
        onNavigate={() => ui.setMobileHistoryOpen(false)}
        onAfterDeleteCurrent={() => gateway.navigate("/qa")}
        footer={
          <QuotaIndicator
            view={quota.query.data ?? null}
            admin={quota.admin}
            loading={quota.query.isFetching}
            failed={quota.query.isError}
            onRefresh={() => void quota.query.refetch()}
          />
        }
      />
      <QaMainColumn
        snapshot={snapshot}
        historyCollapsed={ui.historyCollapsed}
        onToggleHistory={() => ui.setHistoryCollapsed((value) => !value)}
        onOpenMobileHistory={ui.openMobileHistory}
        notice={notice}
        actionError={actionError}
        reconnectAvailable={gateway.conversation.reconnectAvailable}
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
