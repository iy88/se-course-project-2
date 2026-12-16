import type { Editor } from "@tiptap/core";
import { EditorContent, useEditor } from "@tiptap/react";
import {
  forwardRef,
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  type ForwardedRef,
  type MutableRefObject,
} from "react";
import type { SectionMaterialReference } from "./api";
import { courseEditorExtensions } from "./courseEditorExtensions";
import { collectMaterialReferenceIds } from "./materialMarkdown";
import {
  MaterialReferencePreviewContext,
  type MaterialReferencePreviewContextValue,
} from "./MaterialReferenceNode";
import {
  buildMaterialInsertTransaction,
  findMaterialNodePosition,
  selectMaterialNode,
} from "./wysiwygTransactions";
import { WysiwygToolbar } from "./WysiwygToolbar";

export type WysiwygEditorHandle = {
  insertMaterialNode: (referenceId: string) => boolean;
};

type WysiwygEditorProps = {
  markdown: string;
  references: SectionMaterialReference[];
  courseId: string;
  sectionId: string;
  contentId: string;
  draftRevision: number;
  persistedIds: ReadonlySet<string>;
  mediaByRef: Readonly<Record<string, { fileName: string }>>;
  disabled: boolean;
  onMarkdownChange: (markdown: string, materialReferenceIds: string[]) => void;
};

type SelectionRefs = {
  lastKnownMarkdownRef: MutableRefObject<string>;
  lastSelectionRef: MutableRefObject<number | null>;
  pendingFocusRef: MutableRefObject<boolean>;
};

function useWysiwygSync(
  editor: Editor | null,
  markdown: string,
  disabled: boolean,
  refs: SelectionRefs,
): void {
  useEffect(() => {
    if (!editor || editor.isDestroyed) return;
    if (markdown === refs.lastKnownMarkdownRef.current) return;
    try {
      const parsed = editor.markdown?.parse(markdown);
      if (parsed) editor.commands.setContent(parsed, { emitUpdate: false });
      refs.lastKnownMarkdownRef.current = markdown;
      refs.lastSelectionRef.current = editor.state.selection.from;
    } catch {
      refs.lastKnownMarkdownRef.current = markdown;
    }
  }, [editor, markdown, refs.lastKnownMarkdownRef, refs.lastSelectionRef]);

  useEffect(() => {
    if (!editor || editor.isDestroyed) return;
    if (editor.isEditable !== !disabled) editor.setEditable(!disabled, false);
    if (!disabled && refs.pendingFocusRef.current) {
      refs.pendingFocusRef.current = false;
      editor.view.focus();
    }
  }, [editor, disabled, refs.pendingFocusRef]);
}

function useWysiwygTiptap(
  markdown: string,
  disabled: boolean,
  onMarkdownChange: (markdown: string, materialReferenceIds: string[]) => void,
) {
  const initialMarkdownRef = useRef(markdown);
  const lastKnownMarkdownRef = useRef(markdown);
  const lastSelectionRef = useRef<number | null>(null);
  const pendingFocusRef = useRef(false);
  const readyRef = useRef(false);
  const onMarkdownChangeRef = useRef(onMarkdownChange);
  onMarkdownChangeRef.current = onMarkdownChange;

  const editor = useEditor({
    extensions: courseEditorExtensions,
    content: initialMarkdownRef.current,
    contentType: "markdown",
    editable: !disabled,
    editorProps: {
      attributes: {
        class: "wysiwyg-editor",
        "aria-label": "小节正文所见即所得编辑器",
        "aria-multiline": "true",
      },
    },
    onUpdate: ({ editor: current, transaction }) => {
      if (!readyRef.current || !transaction.docChanged || current.isDestroyed) return;
      const next = current.getMarkdown();
      if (next === lastKnownMarkdownRef.current) return;
      lastKnownMarkdownRef.current = next;
      onMarkdownChangeRef.current(next, collectMaterialReferenceIds(current.getJSON()));
    },
    onSelectionUpdate: ({ editor: current }) => {
      lastSelectionRef.current = current.state.selection.from;
    },
  });

  useEffect(() => {
    if (!editor || editor.isDestroyed) return;
    readyRef.current = true;
    if (lastSelectionRef.current === null) {
      lastSelectionRef.current = editor.state.selection.from;
    }
    return () => {
      readyRef.current = false;
    };
  }, [editor]);

  const selectedRefs = { lastKnownMarkdownRef, lastSelectionRef, pendingFocusRef };
  useWysiwygSync(editor, markdown, disabled, selectedRefs);
  return { editor, ...selectedRefs };
}

function useWysiwygInsertion(
  editor: Editor | null,
  ref: ForwardedRef<WysiwygEditorHandle>,
  refs: SelectionRefs,
): void {
  useImperativeHandle(
    ref,
    () => ({
      insertMaterialNode(referenceId: string) {
        if (!editor || editor.isDestroyed) return false;
        const existing = findMaterialNodePosition(editor.state.doc, referenceId);
        if (existing !== null) {
          editor.view.dispatch(selectMaterialNode(editor.state, existing));
          if (editor.isEditable) editor.view.focus();
          return true;
        }
        const cursor = refs.lastSelectionRef.current ?? editor.state.selection.from;
        const transaction = buildMaterialInsertTransaction(
          editor.state,
          editor.schema,
          referenceId,
          cursor,
        );
        if (!transaction) return false;
        editor.view.dispatch(transaction);
        refs.lastSelectionRef.current = editor.state.selection.from;
        if (editor.isEditable) {
          editor.view.focus();
        } else {
          refs.pendingFocusRef.current = true;
        }
        return true;
      },
    }),
    [editor, ref, refs.lastSelectionRef, refs.pendingFocusRef],
  );
}

export const WysiwygEditor = forwardRef<WysiwygEditorHandle, WysiwygEditorProps>(
  function WysiwygEditor(
    {
      markdown,
      references,
      courseId,
      sectionId,
      contentId,
      draftRevision,
      persistedIds,
      mediaByRef,
      disabled,
      onMarkdownChange,
    },
    ref,
  ) {
    const { editor, lastKnownMarkdownRef, lastSelectionRef, pendingFocusRef } = useWysiwygTiptap(
      markdown,
      disabled,
      onMarkdownChange,
    );
    useWysiwygInsertion(editor, ref, { lastKnownMarkdownRef, lastSelectionRef, pendingFocusRef });

    const previewContext = useMemo<MaterialReferencePreviewContextValue>(
      () => ({
        courseId,
        sectionId,
        contentId,
        draftRevision,
        references,
        persistedIds,
        mediaByRef,
        editable: !disabled,
      }),
      [
        courseId,
        sectionId,
        contentId,
        draftRevision,
        references,
        persistedIds,
        mediaByRef,
        disabled,
      ],
    );

    return (
      <MaterialReferencePreviewContext.Provider value={previewContext}>
        <div className="wysiwyg-editor-shell">
          <WysiwygToolbar editor={editor} disabled={disabled} />
          <div className="markdown-frame wysiwyg-frame">
            <EditorContent editor={editor} />
          </div>
        </div>
      </MaterialReferencePreviewContext.Provider>
    );
  },
);
