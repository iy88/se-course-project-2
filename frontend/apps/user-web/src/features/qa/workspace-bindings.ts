import type { QaComponents } from "./component-types";
import { questionEditor } from "./ContextLimitAlert";
import type { QaComposerProps } from "./QaComposer";
import type { QaMessageListContentProps } from "./QaMessageListContent";
import type { useComposerActions } from "./useComposerActions";
import type { useConversationActions } from "./useConversationActions";
import type { useQaGateway } from "./useQaGateway";

type Gateway = ReturnType<typeof useQaGateway>;
type Composer = ReturnType<typeof useComposerActions>;
type Actions = ReturnType<typeof useConversationActions>;

export function buildMessageAreaProps(
  gateway: Gateway,
  composer: Composer,
  actions: Actions,
  components: QaComponents,
  generating: boolean,
  loadingSession: boolean,
  openCitation: (citationId: string, answerVersionId: string) => void,
): QaMessageListContentProps {
  return {
    snapshot: gateway.snapshot,
    olderMessages: gateway.conversation.olderMessages,
    loadingSession,
    loadError: gateway.conversation.loadError,
    generating,
    busy: generating || composer.sending || gateway.conversation.reconnectAvailable,
    answerNotices: gateway.conversation.answerNotices,
    activeSessionId: gateway.activeSessionId,
    selectedCitationId: actions.citationPanel?.citationId ?? null,
    onReload: gateway.conversation.reload,
    onCitationSelect: openCitation,
    onEdit: composer.beginEdit,
    onDelete: actions.setPendingDelete,
    onRegenerate: (message) => composer.regenerate(message.messageId),
    onFeedback: (targetType, targetId) => actions.setFeedbackTarget({ targetType, targetId }),
    onActivateAnswer: actions.activateAnswer,
    onCopy: (message) => actions.copyAnswer(message.messageId),
    components,
  };
}

export function buildComposerProps(
  gateway: Gateway,
  composer: Composer,
  components: QaComponents,
  generating: boolean,
  loadingSession: boolean,
): QaComposerProps {
  const error = composer.composerError;
  return {
    sessionId: gateway.activeSessionId,
    disabled: loadingSession || gateway.conversation.reconnectAvailable,
    generating,
    sending: composer.sending,
    editing: composer.editing !== null,
    draft: composer.draft,
    onDraftChange: (value) => {
      composer.setDraft(value);
      composer.setComposerError(null);
    },
    onCancelEdit: composer.cancelEdit,
    attachments: composer.attachments,
    onAttachmentsChange: composer.changeAttachments,
    attachmentBusy: composer.attachmentBusy,
    onAttachmentBusyChange: composer.setAttachmentBusy,
    ensureSession: gateway.ensureSession,
    onSubmit: composer.submitGeneration,
    contextUsage: gateway.snapshot?.messages.length ? gateway.snapshot.contextUsage : null,
    streamStatus: gateway.conversation.streamStatus,
    error,
    onEditRejectedAnswer:
      error && typeof error !== "string" && error.answerId
        ? questionEditor(gateway.snapshot, error.answerId, composer.beginEdit)
        : undefined,
    components,
    options: composer.options,
    onOptionsChange: composer.setOptions,
    capabilities: gateway.capabilities,
    attachmentLimits: gateway.attachmentLimits,
  };
}
