import type { EditorState, Transaction } from "@tiptap/pm/state";
import { NodeSelection, TextSelection } from "@tiptap/pm/state";
import type { Node as ProseMirrorNode, Schema } from "@tiptap/pm/model";

function findTopLevelChild(doc: ProseMirrorNode, cursor: number) {
  let index = 0;
  let start = 0;
  let end = 0;
  let child = doc.child(0);
  for (let candidate = 0; candidate < doc.childCount; candidate += 1) {
    const node = doc.child(candidate);
    const candidateEnd = start + node.nodeSize;
    if (cursor <= candidateEnd || candidate === doc.childCount - 1) {
      index = candidate;
      child = node;
      end = candidateEnd;
      break;
    }
    start = candidateEnd;
  }
  return { index, start, end, child };
}

export function findMaterialNodePosition(doc: ProseMirrorNode, referenceId: string): number | null {
  let found: number | null = null;
  doc.descendants((node, position) => {
    if (found === null && node.type.name === "material" && node.attrs.referenceId === referenceId) {
      found = position;
      return false;
    }
    return true;
  });
  return found;
}

/** Inserts a block material node beside the current block and keeps a valid text cursor. */
export function buildMaterialInsertTransaction(
  state: EditorState,
  schema: Schema,
  referenceId: string,
  cursor: number,
): Transaction | null {
  const materialType = schema.nodes.material;
  const paragraphType = schema.nodes.paragraph;
  if (!materialType || !paragraphType) return null;
  const material = materialType.create({ referenceId });
  const { doc } = state;
  if (doc.childCount === 0) {
    const tr = state.tr.insert(0, [material, paragraphType.create()]);
    tr.setSelection(TextSelection.create(tr.doc, material.nodeSize + 1));
    return tr;
  }
  const boundedCursor = Math.max(0, Math.min(cursor, doc.content.size));
  const target = findTopLevelChild(doc, boundedCursor);
  if (target.child.type.name === "paragraph" && target.child.content.size === 0) {
    const tr = state.tr.replaceWith(target.start, target.end, material);
    const afterMaterial = target.start + material.nodeSize;
    if (target.index + 1 < doc.childCount && doc.child(target.index + 1).isTextblock) {
      tr.setSelection(TextSelection.create(tr.doc, afterMaterial + 1));
    } else {
      tr.insert(afterMaterial, paragraphType.create());
      tr.setSelection(TextSelection.create(tr.doc, afterMaterial + 1));
    }
    return tr;
  }
  const insertAt = target.end;
  const tr = state.tr.insert(insertAt, material);
  const afterMaterial = insertAt + material.nodeSize;
  const nextSibling = target.index + 1 < doc.childCount ? doc.child(target.index + 1) : null;
  if (nextSibling?.isTextblock) {
    tr.setSelection(TextSelection.create(tr.doc, afterMaterial + 1));
  } else {
    tr.insert(afterMaterial, paragraphType.create());
    tr.setSelection(TextSelection.create(tr.doc, afterMaterial + 1));
  }
  return tr;
}

export function selectMaterialNode(editorState: EditorState, position: number): Transaction {
  return editorState.tr
    .setSelection(NodeSelection.create(editorState.doc, position))
    .scrollIntoView();
}
