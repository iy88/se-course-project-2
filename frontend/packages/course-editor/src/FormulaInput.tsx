import { useEffect, useRef, useState, type ReactNode } from "react";
import { createPortal } from "react-dom";
import { KatexMath, renderKatex } from "@project2/ui/course-markdown";

type Props = {
  disabled?: boolean;
  initial?: string;
  fixedDisplay?: boolean;
  onInsert: (expression: string, display: boolean) => void;
  children?: ReactNode;
};

const samples = [
  ["分式", String.raw`\frac{a}{b}`],
  ["根式", String.raw`\sqrt{x}`],
  ["求和", String.raw`\sum_{i=1}^{n} x_i`],
  ["积分", String.raw`\int_0^1 f(x)\,dx`],
  ["矩阵", String.raw`\begin{pmatrix}a&b\\c&d\end{pmatrix}`],
] as const;

export function FormulaInput({ disabled, initial, fixedDisplay, onInsert, children }: Props) {
  const [open, setOpen] = useState(false);
  const label = initial ? "编辑公式" : "插入公式";
  return (
    <>
      <button
        type="button"
        className={children ? "formula-edit" : "editor-icon-button formula-trigger"}
        title={label}
        aria-label={label}
        disabled={disabled}
        onMouseDown={(event) => event.preventDefault()}
        onClick={() => setOpen(true)}
      >
        {children ?? <span aria-hidden="true">∑</span>}
      </button>
      {open &&
        createPortal(
          <FormulaDialog
            initial={initial}
            fixedDisplay={fixedDisplay}
            disabled={disabled}
            onInsert={onInsert}
            onClose={() => setOpen(false)}
          />,
          document.body,
        )}
    </>
  );
}

function useValidFormula(expression: string, display: boolean) {
  const [valid, setValid] = useState("");
  const token = JSON.stringify([expression, display]);
  useEffect(() => {
    let active = true;
    if (expression && (display || !expression.includes("\n")) && !expression.includes("$")) {
      void renderKatex(expression, display).then((result) => {
        if (active) setValid(result ? token : "");
      });
    }
    return () => {
      active = false;
    };
  }, [expression, display, token]);
  return valid === token;
}

function FormulaDialog({
  initial = "",
  fixedDisplay,
  onInsert,
  onClose,
  disabled,
}: Props & { onClose: () => void }) {
  const [value, setValue] = useState(initial);
  const [display, setDisplay] = useState(fixedDisplay ?? false);
  const ref = useRef<HTMLDialogElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);
  const expression = value.trim();
  const valid = useValidFormula(expression, display);
  useEffect(() => {
    const node = ref.current;
    node?.showModal();
    input.current?.focus();
    return () => node?.close();
  }, []);
  return (
    <dialog
      ref={ref}
      className="formula-dialog"
      aria-label="LaTeX 公式"
      onCancel={onClose}
      onKeyDown={(event) => event.stopPropagation()}
      onClick={(event) => event.stopPropagation()}
    >
      <h3>LaTeX 公式</h3>
      <div className="actions">
        {samples.map(([label, tex]) => (
          <button
            type="button"
            className="button button-secondary button-sm"
            key={label}
            onClick={() => {
              const node = input.current;
              const start = node?.selectionStart ?? value.length;
              const end = node?.selectionEnd ?? value.length;
              setValue(value.slice(0, start) + tex + value.slice(end));
              requestAnimationFrame(() => {
                node?.focus();
                node?.setSelectionRange(start + tex.length, start + tex.length);
              });
            }}
          >
            {label}
          </button>
        ))}
      </div>
      <label className="field">
        表达式
        <textarea
          ref={input}
          value={value}
          rows={3}
          maxLength={4096}
          placeholder={String.raw`例如 \frac{1}{n}\sum_{i=1}^n x_i`}
          onChange={(e) => setValue(e.target.value)}
        />
      </label>
      {fixedDisplay === undefined && (
        <label>
          <input type="checkbox" checked={display} onChange={(e) => setDisplay(e.target.checked)} />{" "}
          独立成行
        </label>
      )}
      <div className="formula-preview" aria-live="polite">
        {!expression ? (
          "公式预览"
        ) : valid ? (
          <KatexMath expression={expression} display={display} />
        ) : (
          "请检查表达式，输入时无需添加 $ 定界符。"
        )}
      </div>
      <div className="actions">
        <button type="button" className="button button-secondary" onClick={onClose}>
          取消
        </button>
        <button
          type="button"
          className="button"
          disabled={disabled || !valid}
          onClick={() => {
            onInsert(expression, display);
            onClose();
          }}
        >
          {initial ? "更新公式" : "插入公式"}
        </button>
      </div>
    </dialog>
  );
}
