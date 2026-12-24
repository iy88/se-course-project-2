import { Node, mergeAttributes } from "@tiptap/core";
import { NodeViewWrapper, ReactNodeViewRenderer, type ReactNodeViewProps } from "@tiptap/react";
import { createContext, useContext } from "react";
import type { SectionMaterialReference } from "./api";
import { findMaterialTokenStart, tokenizeMaterialLine } from "./materialMarkdown";
import { MaterialReferencePreview } from "./MaterialReferencePreview";

export type MaterialReferencePreviewContextValue = {
  courseId: string;
  sectionId: string;
  contentId: string;
  draftRevision: number;
  references: SectionMaterialReference[];
  persistedIds: ReadonlySet<string>;
  mediaByRef: Readonly<Record<string, { fileName: string }>>;
  editable: boolean;
};

export const MaterialReferencePreviewContext =
  createContext<MaterialReferencePreviewContextValue | null>(null);

function MaterialReferenceNodeView({ node, selected, deleteNode, editor }: ReactNodeViewProps) {
  const context = useContext(MaterialReferencePreviewContext);
  const referenceId = typeof node.attrs.referenceId === "string" ? node.attrs.referenceId : "";
  const reference = context?.references.find((item) => item.referenceId === referenceId);
  const editable = context?.editable ?? editor.isEditable;
  return (
    <NodeViewWrapper
      className={selected ? "material-node is-selected" : "material-node"}
      data-reference-id={referenceId}
      contentEditable={false}
    >
      <div className="material-node-body" contentEditable={false}>
        {context && reference ? (
          <MaterialReferencePreview
            courseId={context.courseId}
            sectionId={context.sectionId}
            contentId={context.contentId}
            draftRevision={context.draftRevision}
            reference={reference}
            persisted={context.persistedIds.has(reference.referenceId)}
            fileName={context.mediaByRef[reference.referenceId]?.fileName}
          />
        ) : (
          <span className="markdown-missing" role="note">
            未找到资料引用：{referenceId || "未知引用"}
          </span>
        )}
        {editable ? (
          <div className="material-node-actions">
            <button
              type="button"
              className="button button-secondary button-sm"
              onClick={() => deleteNode()}
              aria-label={`删除资料引用 ${referenceId}`}
            >
              删除资料引用
            </button>
          </div>
        ) : null}
      </div>
    </NodeViewWrapper>
  );
}

export const MaterialReferenceNode = Node.create({
  name: "material",
  group: "block",
  atom: true,
  selectable: true,
  draggable: false,

  addAttributes() {
    return {
      referenceId: {
        default: null,
        parseHTML: (element) => element.getAttribute("data-material-reference"),
        renderHTML: (attributes) => ({ "data-material-reference": attributes.referenceId }),
      },
    };
  },

  parseHTML() {
    return [{ tag: "div[data-material-reference]" }];
  },

  renderHTML({ HTMLAttributes }) {
    return [
      "div",
      mergeAttributes(HTMLAttributes, {
        class: "material-node",
      }),
    ];
  },

  addNodeView() {
    return ReactNodeViewRenderer(MaterialReferenceNodeView);
  },

  markdownTokenizer: {
    name: "material",
    level: "block",
    start: findMaterialTokenStart,
    tokenize: tokenizeMaterialLine,
  },

  parseMarkdown(token) {
    return { type: "material", attrs: { referenceId: token.referenceId } };
  },

  renderMarkdown(node) {
    return `::material{ref="${node.attrs?.referenceId ?? ""}"}`;
  },
});
