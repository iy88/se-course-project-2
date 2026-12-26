import { EditorIcon, type EditorAction } from "./EditorIcon";
import type { Editor } from "@tiptap/core";
import { useEditorState } from "@tiptap/react";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { normalizeAllowedLinkTarget } from "./linkTarget";

import { FormulaInput } from "./FormulaInput";
type ToolbarState = {
  paragraph: boolean;
  heading1: boolean;
  heading2: boolean;
  heading3: boolean;
  bold: boolean;
  italic: boolean;
  code: boolean;
  bulletList: boolean;
  orderedList: boolean;
  blockquote: boolean;
  codeBlock: boolean;
  link: boolean;
  canUndo: boolean;
  canRedo: boolean;
  canSink: boolean;
  canLift: boolean;
};

type RunCommand = (command: (editor: Editor) => void) => void;

const emptyState: ToolbarState = {
  paragraph: false,
  heading1: false,
  heading2: false,
  heading3: false,
  bold: false,
  italic: false,
  code: false,
  bulletList: false,
  orderedList: false,
  blockquote: false,
  codeBlock: false,
  link: false,
  canUndo: false,
  canRedo: false,
  canSink: false,
  canLift: false,
};

function readToolbarState(editor: Editor | null): ToolbarState {
  if (!editor) return emptyState;
  return {
    paragraph: editor.isActive("paragraph"),
    heading1: editor.isActive("heading", { level: 1 }),
    heading2: editor.isActive("heading", { level: 2 }),
    heading3: editor.isActive("heading", { level: 3 }),
    bold: editor.isActive("bold"),
    italic: editor.isActive("italic"),
    code: editor.isActive("code"),
    bulletList: editor.isActive("bulletList"),
    orderedList: editor.isActive("orderedList"),
    blockquote: editor.isActive("blockquote"),
    codeBlock: editor.isActive("codeBlock"),
    link: editor.isActive("link"),
    canUndo: editor.can().undo(),
    canRedo: editor.can().redo(),
    canSink: editor.can().sinkListItem("listItem"),
    canLift: editor.can().liftListItem("listItem"),
  };
}

function ToolbarButton({
  label,
  title,
  pressed,
  disabled,
  onClick,
}: {
  label: EditorAction;
  title?: string;
  pressed?: boolean;
  disabled?: boolean;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      className="editor-icon-button"
      aria-label={label}
      title={title ?? label}
      aria-pressed={pressed}
      disabled={disabled}
      onClick={onClick}
    >
      <EditorIcon name={label} />
    </button>
  );
}

function HistoryGroup({
  run,
  disabled,
  state,
}: {
  run: RunCommand;
  disabled: boolean;
  state: ToolbarState;
}) {
  return (
    <div className="wysiwyg-toolbar-group" role="group" aria-label="撤销与重做">
      <ToolbarButton
        label="撤销"
        disabled={disabled || !state.canUndo}
        onClick={() => run((editor) => editor.chain().focus().undo().run())}
      />
      <ToolbarButton
        label="重做"
        disabled={disabled || !state.canRedo}
        onClick={() => run((editor) => editor.chain().focus().redo().run())}
      />
    </div>
  );
}

function HeadingGroup({
  run,
  disabled,
  state,
}: {
  run: RunCommand;
  disabled: boolean;
  state: ToolbarState;
}) {
  return (
    <div className="wysiwyg-toolbar-group" role="group" aria-label="段落与标题">
      <ToolbarButton
        label="正文"
        pressed={state.paragraph}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().setParagraph().run())}
      />
      {([1, 2, 3] as const).map((level) => (
        <ToolbarButton
          key={level}
          label={`标题 ${level}`}
          pressed={state[`heading${level}` as "heading1" | "heading2" | "heading3"]}
          disabled={disabled}
          onClick={() => run((editor) => editor.chain().focus().toggleHeading({ level }).run())}
        />
      ))}
    </div>
  );
}

function InlineGroup({
  run,
  disabled,
  state,
  linkFormOpen,
  onOpenLinkForm,
}: {
  run: RunCommand;
  disabled: boolean;
  state: ToolbarState;
  linkFormOpen: boolean;
  onOpenLinkForm: () => void;
}) {
  return (
    <div className="wysiwyg-toolbar-group" role="group" aria-label="文字样式">
      <ToolbarButton
        label="粗体"
        pressed={state.bold}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().toggleBold().run())}
      />
      <ToolbarButton
        label="斜体"
        pressed={state.italic}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().toggleItalic().run())}
      />
      <ToolbarButton
        label="行内代码"
        pressed={state.code}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().toggleCode().run())}
      />
      <ToolbarButton
        label="链接"
        title="设置链接"
        pressed={state.link || linkFormOpen}
        disabled={disabled}
        onClick={onOpenLinkForm}
      />
    </div>
  );
}

function ListAndBlockGroup({
  run,
  disabled,
  state,
}: {
  run: RunCommand;
  disabled: boolean;
  state: ToolbarState;
}) {
  return (
    <div className="wysiwyg-toolbar-group" role="group" aria-label="列表与块">
      <ToolbarButton
        label="项目符号列表"
        pressed={state.bulletList}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().toggleBulletList().run())}
      />
      <ToolbarButton
        label="编号列表"
        pressed={state.orderedList}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().toggleOrderedList().run())}
      />
      <ToolbarButton
        label="减少缩进"
        disabled={disabled || !state.canLift}
        onClick={() => run((editor) => editor.chain().focus().liftListItem("listItem").run())}
      />
      <ToolbarButton
        label="增加缩进"
        disabled={disabled || !state.canSink}
        onClick={() => run((editor) => editor.chain().focus().sinkListItem("listItem").run())}
      />
      <ToolbarButton
        label="引用"
        pressed={state.blockquote}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().toggleBlockquote().run())}
      />
      <ToolbarButton
        label="代码块"
        pressed={state.codeBlock}
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().toggleCodeBlock().run())}
      />
      <ToolbarButton
        label="分隔线"
        disabled={disabled}
        onClick={() => run((editor) => editor.chain().focus().setHorizontalRule().run())}
      />
    </div>
  );
}

function LinkForm({
  editor,
  disabled,
  initialHref,
  onClose,
}: {
  editor: Editor;
  disabled: boolean;
  initialHref: string;
  onClose: () => void;
}) {
  const [href, setHref] = useState(initialHref);
  const [error, setError] = useState("");
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    inputRef.current?.focus();
  }, []);

  function applyLink(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (disabled) return;
    const target = normalizeAllowedLinkTarget(href);
    if (!target) {
      setError("链接地址仅支持 http、https、mailto 或站内路径。");
      return;
    }
    if (editor.state.selection.empty && !editor.isActive("link")) {
      setError("请先选择要添加链接的文字。");
      return;
    }
    editor.chain().focus().extendMarkRange("link").setLink({ href: target }).run();
    onClose();
  }

  function removeLink() {
    if (disabled) return;
    editor.chain().focus().extendMarkRange("link").unsetLink().run();
    onClose();
  }

  return (
    <form id="wysiwyg-link-form" className="wysiwyg-link-form" onSubmit={applyLink}>
      <label className="field field-grow">
        <span>链接地址</span>
        <input
          ref={inputRef}
          value={href}
          onChange={(event) => {
            setHref(event.target.value);
            setError("");
          }}
          placeholder="https://example.com 或 /courses"
          disabled={disabled}
        />
      </label>
      <div className="actions">
        <button type="submit" className="button button-sm" disabled={disabled}>
          应用链接
        </button>
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={disabled || !editor.isActive("link")}
          onClick={removeLink}
        >
          移除链接
        </button>
        <button type="button" className="button button-secondary button-sm" onClick={onClose}>
          取消
        </button>
      </div>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
    </form>
  );
}

export function WysiwygToolbar({ editor, disabled }: { editor: Editor | null; disabled: boolean }) {
  const state =
    useEditorState({ editor, selector: ({ editor: current }) => readToolbarState(current) }) ??
    emptyState;
  const [linkFormOpen, setLinkFormOpen] = useState(false);
  const unavailable = disabled || !editor;
  const currentHref = editor?.getAttributes("link").href;
  const linkHref = typeof currentHref === "string" ? currentHref : "";

  function run(command: (current: Editor) => void) {
    if (!editor || disabled) return;
    command(editor);
  }

  function openLinkForm() {
    if (!editor || disabled) return;
    setLinkFormOpen(true);
  }

  return (
    <div className="wysiwyg-toolbar-region">
      <div className="wysiwyg-toolbar" role="toolbar" aria-label="正文格式工具栏">
        <HistoryGroup run={run} disabled={unavailable} state={state} />
        <HeadingGroup run={run} disabled={unavailable} state={state} />
        <InlineGroup
          run={run}
          disabled={unavailable}
          state={state}
          linkFormOpen={linkFormOpen}
          onOpenLinkForm={openLinkForm}
        />
        <FormulaInput
          disabled={unavailable}
          onInsert={(expression, display) =>
            run((current) =>
              current
                .chain()
                .focus()
                .insertContent({
                  type: display ? "blockFormula" : "inlineFormula",
                  attrs: { expression },
                })
                .run(),
            )
          }
        />
        <ListAndBlockGroup run={run} disabled={unavailable} state={state} />
      </div>
      {linkFormOpen && editor ? (
        <LinkForm
          editor={editor}
          disabled={disabled}
          initialHref={linkHref}
          onClose={() => setLinkFormOpen(false)}
        />
      ) : null}
    </div>
  );
}
