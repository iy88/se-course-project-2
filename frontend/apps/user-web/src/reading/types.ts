import type { ComponentType, ReactNode } from "react";
import type { MarkdownDisplayProps as SharedMarkdownDisplayProps } from "@project2/api-client";

/** Shared markdown host contract; the reading slice mirrors the same reference shape. */
export type MarkdownDisplayProps<RenderResult = ReactNode> =
  SharedMarkdownDisplayProps<RenderResult>;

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
