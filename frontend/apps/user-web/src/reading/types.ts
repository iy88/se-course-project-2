import type { ComponentType, ReactNode } from "react";
import type { SectionMaterialReference } from "./api";

/**
 * Mirrors the `@project2/contracts` course-composition `MarkdownDisplayProps` until the shared
 * safe renderer from slice 01 is injected at the composition root. Keeping the shape identical
 * lets the host swap the implementation without touching the reading pages.
 */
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
