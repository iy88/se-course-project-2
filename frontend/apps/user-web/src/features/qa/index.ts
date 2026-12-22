export { AttachmentCard } from "./AttachmentCard";
export { AttachmentPicker } from "./AttachmentPicker";
export { CitationMark } from "./CitationMark";
export { CitationPanel } from "./CitationPanel";
export { QaEntryButton, QaEntryLink } from "./QaEntryLink";
export { QaComposer, type QaComposerProps } from "./QaComposer";
export { QaGenerationOptionsControl } from "./QaGenerationOptionsControl";
export { QaGenerationOptionsSummary } from "./QaGenerationOptionsSummary";

import type { QaComponents } from "@project2/api-client";
import { AttachmentCard } from "./AttachmentCard";
import { AttachmentPicker } from "./AttachmentPicker";
import { CitationMark } from "./CitationMark";
import { CitationPanel } from "./CitationPanel";

/** Shared attachment and citation slots ready for the workspace owner to mount. */
export const qaAttachmentComponents: Pick<
  QaComponents,
  "AttachmentPicker" | "AttachmentCard" | "CitationMark" | "CitationPanel"
> = {
  AttachmentPicker,
  AttachmentCard,
  CitationMark,
  CitationPanel,
};
