import { useEffect, useRef, useState } from "react";

export function useComposerEditor(draft: string, editing: boolean) {
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const selectionRef = useRef<{ start: number; end: number } | null>(null);
  const [preview, setPreview] = useState(false);

  useEffect(() => {
    setPreview(false);
  }, [editing]);

  useEffect(() => {
    const textarea = textareaRef.current;
    if (!textarea) return;
    textarea.style.height = "auto";
    textarea.style.height = `${Math.min(textarea.scrollHeight, 200)}px`;
  }, [draft, preview]);

  useEffect(() => {
    if (editing && !preview) textareaRef.current?.focus();
  }, [editing, preview]);

  function restoreSelection() {
    const textarea = textareaRef.current;
    if (!textarea) return;
    textarea.focus();
    const selection = selectionRef.current;
    if (!selection) return;
    textarea.setSelectionRange(
      Math.min(selection.start, textarea.value.length),
      Math.min(selection.end, textarea.value.length),
    );
  }

  function togglePreview() {
    if (preview) {
      setPreview(false);
      requestAnimationFrame(restoreSelection);
      return;
    }
    const textarea = textareaRef.current;
    selectionRef.current = textarea
      ? { start: textarea.selectionStart, end: textarea.selectionEnd }
      : null;
    setPreview(true);
  }

  function focusDraft() {
    if (preview) togglePreview();
    else textareaRef.current?.focus();
  }

  return { preview, textareaRef, togglePreview, focusDraft };
}
