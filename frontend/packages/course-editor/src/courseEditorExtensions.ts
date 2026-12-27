import { InlineFormula, BlockFormula } from "./FormulaNode";
import { Markdown } from "@tiptap/markdown";
import StarterKit from "@tiptap/starter-kit";
import { isAllowedLinkTarget } from "./linkTarget";
import { MaterialReferenceNode } from "./MaterialReferenceNode";

export const courseEditorExtensions = [
  Markdown.configure({ indentation: { style: "space", size: 2 } }),
  StarterKit.configure({
    underline: false,
    trailingNode: false,
    heading: { levels: [1, 2, 3, 4, 5, 6] },
    link: {
      openOnClick: false,
      autolink: false,
      linkOnPaste: false,
      markdownLinks: false,
      enableClickSelection: false,
      protocols: [],
      HTMLAttributes: { target: "_blank", rel: "noopener noreferrer" },
      isAllowedUri: (url) => isAllowedLinkTarget(url),
    },
  }),
  MaterialReferenceNode,
  InlineFormula,
  BlockFormula,
];
