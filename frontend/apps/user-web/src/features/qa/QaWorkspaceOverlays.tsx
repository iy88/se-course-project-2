import type { QaComponents } from "./component-types";
import { QaCitationOverlay, QaDeleteDialog, QaFeedbackDialog } from "./QaOverlays";
import type { useComposerActions } from "./useComposerActions";
import type { useConversationActions } from "./useConversationActions";
import type { useQaGateway } from "./useQaGateway";
import type { useWorkspaceUi } from "./useWorkspaceUi";

export function QaWorkspaceOverlays({
  gateway,
  actions,
  composer,
  ui,
  components,
  generating,
  onNotice,
}: {
  gateway: ReturnType<typeof useQaGateway>;
  actions: ReturnType<typeof useConversationActions>;
  composer: ReturnType<typeof useComposerActions>;
  ui: ReturnType<typeof useWorkspaceUi>;
  components: QaComponents;
  generating: boolean;
  onNotice: (message: string) => void;
}) {
  const CitationPanel = components.CitationPanel;
  const AnswerFeedbackAction = components.AnswerFeedbackAction;
  const archived =
    gateway.snapshot?.archivedAt !== null && gateway.snapshot?.archivedAt !== undefined;
  return (
    <>
      <QaCitationOverlay
        citationPanel={actions.citationPanel}
        snapshot={gateway.snapshot}
        activeSessionId={gateway.activeSessionId}
        isMobile={ui.isMobile}
        onClose={() => actions.setCitationPanel(null)}
        onSelect={(citationId) =>
          actions.citationPanel &&
          actions.setCitationPanel({
            citationId,
            answerVersionId: actions.citationPanel.answerVersionId,
          })
        }
        onFeedback={
          archived
            ? undefined
            : (citation) =>
                actions.setFeedbackTarget({
                  targetType: "citation",
                  targetId: citation.citationId,
                })
        }
        onRetry={() => void gateway.refreshSnapshot()}
        CitationPanel={CitationPanel}
      />
      <QaDeleteDialog
        pendingDelete={actions.pendingDelete}
        onCancel={() => actions.setPendingDelete(null)}
        onConfirm={actions.confirmDeleteMessage}
      />
      <QaFeedbackDialog
        feedbackTarget={actions.feedbackTarget}
        disabled={archived || generating || composer.sending}
        onClose={() => actions.setFeedbackTarget(null)}
        onSubmitted={() => onNotice("反馈已提交。")}
        AnswerFeedbackAction={AnswerFeedbackAction}
      />
    </>
  );
}
