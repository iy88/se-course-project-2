import type { QaComponents } from "../../src/features/qa/component-types";
import { DefaultAttachmentCard } from "./components/AttachmentCard";
import { DefaultAttachmentPicker } from "./components/AttachmentPicker";
import { DefaultCitationMark, DefaultCitationPanel } from "./components/Citation";
import { DefaultAnswerFeedbackAction } from "./components/FeedbackAction";
import { DefaultQuotaIndicator } from "./components/QuotaIndicator";

/** Test-only stand-ins for the 02/04 components that the shared baseline will supply. */
export const qaComponents: QaComponents = {
  AttachmentPicker: DefaultAttachmentPicker,
  AttachmentCard: DefaultAttachmentCard,
  CitationMark: DefaultCitationMark,
  CitationPanel: DefaultCitationPanel,
  AnswerFeedbackAction: DefaultAnswerFeedbackAction,
  QuotaIndicator: DefaultQuotaIndicator,
};
