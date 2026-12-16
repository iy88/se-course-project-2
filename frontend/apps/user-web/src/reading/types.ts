import type { ComponentType, ReactNode } from "react";
import type { SectionMaterialReference } from "./api";

/** Mirrors `@project2/contracts` course-composition `MarkdownDisplayProps` for the reading host. */
export interface MarkdownDisplayProps<RenderResult = ReactNode> {
  markdown: string;
  references: readonly SectionMaterialReference[];
  renderReference: (reference: SectionMaterialReference) => RenderResult;
}

export type MarkdownRenderer = ComponentType<MarkdownDisplayProps<ReactNode>>;

/** Feedback targets this slice owns: course metadata, chapter metadata and section content. */
export type FeedbackTarget =
  | { targetType: "course"; type: "course_metadata"; targetId: string; contentId: string }
  | {
      targetType: "chapter";
      type: "chapter_metadata";
      targetId: string;
      contentId: string;
      courseId: string;
    }
  | {
      targetType: "section";
      type: "section_content";
      targetId: string;
      contentId: string;
      courseId: string;
    };
