import type { components } from "./generated";

export type MaterialReference = components["schemas"]["SectionMaterialReference"];

export interface MarkdownDisplayProps<RenderResult> {
  markdown: string;
  references: readonly MaterialReference[];
  // The host chooses a placeholder or a currently authorized same-origin opening entry.
  renderReference: (reference: MaterialReference) => RenderResult;
}
