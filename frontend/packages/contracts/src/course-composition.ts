import type { components } from "./generated";

export type MaterialReference = components["schemas"]["SectionMaterialReference"];

export interface ConfirmedDraftMaterial {
  materialId: string;
  logicalFileId: string;
  fileName: string;
  mediaType: string;
}

export interface CourseMaterialPickerProps {
  courseId: string;
  contentId: string;
  draftRevision: number;
  onInsert: (file: ConfirmedDraftMaterial) => void;
  onDismiss: () => void;
}

export interface MarkdownDisplayProps<RenderResult> {
  markdown: string;
  references: readonly MaterialReference[];
  // The host chooses a placeholder or a currently authorized same-origin opening entry.
  renderReference: (reference: MaterialReference) => RenderResult;
}

type FeedbackTarget<T> = T extends object ? Omit<T, "description" | "relatedMaterials"> : never;

export interface CourseFeedbackComposerProps {
  target: FeedbackTarget<components["schemas"]["SubmitFeedbackRequest"]>;
  onSubmitted: (feedbackId: string) => void;
  onDismiss: () => void;
}

// Discovery loads its own public data. The Dashboard must not pass personal learning history.
export interface CourseDiscoveryWidgetProps {
  onCourseOpen: (courseId: string) => void;
}
