import type { QaComponents } from "./component-types";
import { AttachmentCard } from "./AttachmentCard";
import { AttachmentPicker } from "./AttachmentPicker";
import { CitationMark } from "./CitationMark";
import { CitationPanel } from "./CitationPanel";
import { AnswerFeedbackAction } from "../feedback/AnswerFeedbackAction";
import { QuotaIndicator } from "../account/quota";

export const productionQaComponents: QaComponents = {
  AttachmentPicker,
  AttachmentCard,
  CitationMark,
  CitationPanel,
  AnswerFeedbackAction,
  QuotaIndicator,
};
