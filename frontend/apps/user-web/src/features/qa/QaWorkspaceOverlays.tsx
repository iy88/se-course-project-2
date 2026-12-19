import { DefaultAnswerFeedbackAction, DefaultCitationPanel, type QaComponents } from "./defaults";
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
  const CitationPanel = components.CitationPanel ?? DefaultCitationPanel;
  const AnswerFeedbackAction = components.AnswerFeedbackAction ?? DefaultAnswerFeedbackAction;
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
        onFeedback={(citation) =>
          actions.setFeedbackTarget({ targetType: "citation", targetId: citation.citationId })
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
        disabled={generating || composer.sending}
        onClose={() => actions.setFeedbackTarget(null)}
        onSubmitted={() => onNotice("反馈已提交。")}
        AnswerFeedbackAction={AnswerFeedbackAction}
      />
    </>
  );
}
