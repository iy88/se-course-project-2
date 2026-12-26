import { useEffect, useRef, useState } from "react";
import type { components } from "@project2/api-client";
import { CourseMarkdown } from "@project2/ui/course-markdown";
import { courseAuthoringApi, type CourseDraftView } from "./api";
import { FormulaInput } from "./FormulaInput";
import { formulaMarkdown } from "./FormulaNode";
import { courseErrorMessage, isConflict } from "./messages";
import { UnsavedChangesDialog } from "./sectionNavigationGuard";
import "./practice-editor.css";

type Item = components["schemas"]["PracticeItem"];
type Field = Item & { id: string };
type Props = {
  draft: CourseDraftView;
  revision: number;
  onSaved: (value: number) => void;
  onRefresh: () => Promise<unknown>;
  onDirtyChange: (value: boolean) => void;
};

function blank(kind: Item["kind"]): Field {
  return {
    id: crypto.randomUUID(),
    kind,
    stem: "",
    options: kind === "BOOLEAN" ? ["正确", "错误"] : ["", "", "", ""],
    answer: -1,
  };
}
function toFields(draft: CourseDraftView, target: string): Field[] {
  return (draft.practices?.find((p) => (p.sectionId ?? "") === target)?.questions ?? []).map(
    (item) => ({ ...item, id: crypto.randomUUID() }),
  );
}
function errorOf(items: Field[]) {
  const length = items.reduce(
    (total, item) => total + item.stem.length + item.options.join("").length,
    0,
  );
  if (length > 16000) return "题干和选项合计最多 16000 个字符。";
  for (const [index, item] of items.entries()) {
    const prefix = `第 ${index + 1} 题`;
    const options = item.options.map((opt) => opt.trim());
    if (!item.stem.trim()) return prefix + "缺少题干。";
    if (options.some((opt) => !opt)) return prefix + "有空白选项。";
    if (new Set(options).size !== options.length) return prefix + "有重复选项。";
    if (item.answer < 0 || item.answer >= options.length) return prefix + "还没有选定标准答案。";
  }
  return "";
}
function AnswerField({
  item,
  preview,
  update,
}: {
  item: Field;
  preview: boolean;
  update: (patch: Partial<Item>) => void;
}) {
  function removeOption(pos: number) {
    const answer = item.answer === pos ? -1 : item.answer > pos ? item.answer - 1 : item.answer;
    update({ options: item.options.filter((_, i) => i !== pos), answer });
  }
  return (
    <fieldset className="paper-options">
      <legend>选择标准答案</legend>
      {item.options.map((option, pos) => {
        const letter = String.fromCharCode(65 + pos);
        return (
          <div key={pos} className={item.answer === pos ? "paper-option chosen" : "paper-option"}>
            <label>
              <input
                type="radio"
                name={item.id}
                checked={item.answer === pos}
                aria-label={`选择 ${letter} 为标准答案`}
                onChange={() => update({ answer: pos })}
              />
              {letter}
            </label>
            {item.kind === "BOOLEAN" || preview ? (
              <CourseMarkdown markdown={option} references={[]} />
            ) : (
              <input
                type="text"
                aria-label={`选项 ${letter}`}
                maxLength={500}
                value={option}
                placeholder={`输入选项 ${letter}`}
                onChange={(e) =>
                  update({
                    options: item.options.map((x, i) => (i === pos ? e.target.value : x)),
                  })
                }
              />
            )}
            {item.answer === pos && <small>答案</small>}
            {item.kind === "SINGLE" && !preview && item.options.length > 2 && (
              <button
                type="button"
                aria-label={`删除选项 ${letter}`}
                onClick={() => removeOption(pos)}
              >
                ×
              </button>
            )}
          </div>
        );
      })}
      {item.kind === "SINGLE" && !preview && item.options.length < 6 && (
        <button type="button" onClick={() => update({ options: [...item.options, ""] })}>
          ＋ 添加选项
        </button>
      )}
    </fieldset>
  );
}

function QuestionField({
  item,
  index,
  total,
  update,
  remove,
  move,
}: {
  item: Field;
  index: number;
  total: number;
  update: (patch: Partial<Item>) => void;
  remove: () => void;
  move: (shift: number) => void;
}) {
  const stem = useRef<HTMLTextAreaElement>(null);
  const [preview, setPreview] = useState(false);
  return (
    <article id={item.id} className="paper-edit-item">
      <header>
        <strong>
          {index + 1} · {item.kind === "SINGLE" ? "单选题" : "判断题"}
        </strong>
        <div className="actions">
          <button type="button" onClick={() => setPreview(!preview)}>
            {preview ? "编辑" : "预览"}
          </button>
          <button type="button" aria-label="上移题目" disabled={!index} onClick={() => move(-1)}>
            ↑
          </button>
          <button
            type="button"
            aria-label="下移题目"
            disabled={index === total - 1}
            onClick={() => move(1)}
          >
            ↓
          </button>
          <button type="button" onClick={remove}>
            删除题目
          </button>
        </div>
      </header>
      {preview ? (
        <CourseMarkdown markdown={item.stem} references={[]} />
      ) : (
        <div className="paper-stem">
          <textarea
            aria-label={`第 ${index + 1} 题题干`}
            rows={3}
            maxLength={2000}
            ref={stem}
            value={item.stem}
            placeholder="输入题干，可使用 Markdown 和 LaTeX"
            onChange={(e) => update({ stem: e.target.value })}
          />
          <FormulaInput
            onInsert={(expression, display) => {
              const node = stem.current;
              const start = node?.selectionStart ?? item.stem.length;
              const end = node?.selectionEnd ?? start;
              const math = formulaMarkdown(expression, display);
              const added = display ? "\n\n" + math + "\n\n" : math;
              update({ stem: item.stem.slice(0, start) + added + item.stem.slice(end) });
              requestAnimationFrame(() => {
                node?.focus();
                node?.setSelectionRange(start + added.length, start + added.length);
              });
            }}
          />
        </div>
      )}
      <AnswerField item={item} preview={preview} update={update} />
    </article>
  );
}

function usePaperDraft({ draft, revision, onSaved, onRefresh, onDirtyChange }: Props) {
  const [target, setTarget] = useState("");
  const [pending, setPending] = useState<string | null>(null);
  const [local, setLocal] = useState<{ revision: number; items: Field[] } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [conflict, setConflict] = useState(false);
  const [base, setBase] = useState(() => toFields(draft, ""));
  useEffect(() => {
    setBase(toFields(draft, target));
  }, [draft, target]);
  const items = local?.items ?? base;
  function change(next: Field[]) {
    setLocal({ items: next, revision: local?.revision ?? revision });
    onDirtyChange(true);
    setMessage("");
    setError("");
  }
  function choose(id: string) {
    setTarget(id);
    setPending(null);
    setLocal(null);
    onDirtyChange(false);
    setError("");
    setMessage("");
    setConflict(false);
  }
  function move(index: number, shift: number) {
    const next = items.slice();
    next.splice(index + shift, 0, ...next.splice(index, 1));
    change(next);
  }
  async function save() {
    if (!local || busy) return;
    const reason = errorOf(items);
    if (reason) {
      setError(reason);
      return;
    }
    setBusy(true);
    setError("");
    try {
      const questions = items.map(({ kind, stem, options, answer }) => ({
        kind,
        stem,
        options,
        answer,
      }));
      const saved = await courseAuthoringApi.savePractice(draft.courseId, {
        sectionId: target || null,
        draftRevision: local.revision,
        questions,
      });
      onSaved(saved.draftRevision);
      await onRefresh();
      setBase(items);
      setLocal(null);
      onDirtyChange(false);
      setMessage(items.length ? "已保存练习草稿。" : "已移除练习草稿。");
    } catch (failure) {
      setConflict(isConflict(failure));
      setError(courseErrorMessage(failure));
    } finally {
      setBusy(false);
    }
  }
  return {
    target,
    pending,
    setPending,
    local,
    busy,
    error,
    message,
    conflict,
    items,
    change,
    choose,
    move,
    save,
  };
}

type EditorState = ReturnType<typeof usePaperDraft>;

export function PracticeEditor(props: Props) {
  const state = usePaperDraft(props);
  const { draft } = props;
  const { target, pending, setPending, local, busy, items, change, choose, move } = state;
  return (
    <section className="panel paper-editor">
      <div className="panel-heading">
        <h2>练习编排</h2>
        <span className="muted">{items.length} / 40 题</span>
      </div>
      <label className="field">
        <span>绑定位置</span>
        <select
          value={target}
          disabled={busy}
          onChange={(e) => (local ? setPending(e.target.value) : choose(e.target.value))}
        >
          <option value="">课程练习 · {draft.name}</option>
          {draft.chapters.map((chapter) => (
            <optgroup key={chapter.chapterId} label={chapter.title}>
              {chapter.sections.map((s) => (
                <option key={s.sectionId} value={s.sectionId}>
                  {s.title}{" "}
                  {draft.practices?.some((p) => p.sectionId === s.sectionId) ? "· 已有练习" : ""}
                </option>
              ))}
            </optgroup>
          ))}
        </select>
      </label>
      <fieldset disabled={busy} className="paper-items">
        {items.map((item, index) => (
          <QuestionField
            key={item.id}
            item={item}
            index={index}
            total={items.length}
            update={(patch) =>
              change(items.map((old, i) => (i === index ? { ...old, ...patch } : old)))
            }
            move={(shift) => move(index, shift)}
            remove={() => change(items.filter((_, i) => i !== index))}
          />
        ))}
        {!items.length && (
          <div className="paper-empty">
            {local
              ? "保存并通过审核后，此处的练习入口将隐藏。"
              : "还没有题目。选择题型，开始编写练习。"}
          </div>
        )}
      </fieldset>
      <PracticeFooter state={state} onRefresh={props.onRefresh} />
      {pending !== null && (
        <UnsavedChangesDialog
          description="切换练习会丢失当前未保存的题目。"
          onCancel={() => setPending(null)}
          onConfirm={() => choose(pending)}
        />
      )}
    </section>
  );
}

function PracticeFooter({
  state,
  onRefresh,
}: {
  state: EditorState;
  onRefresh: Props["onRefresh"];
}) {
  const { error, message, conflict, change, busy, items, choose, target, local, save } = state;
  function add(kind: Item["kind"]) {
    const item = blank(kind);
    change([...items, item]);
    requestAnimationFrame(() => {
      const card = document.getElementById(item.id);
      card?.querySelector("textarea")?.focus({ preventScroll: true });
      card?.scrollIntoView({ block: "center" });
    });
  }
  return (
    <footer>
      {error && (
        <p role="alert" className="notice notice-error">
          {error}
        </p>
      )}
      {message && <p role="status">{message}</p>}
      <div className="actions">
        <button
          className="button button-secondary"
          disabled={busy || items.length >= 40}
          onClick={() => add("SINGLE")}
        >
          ＋ 单选题
        </button>
        <button
          className="button button-secondary"
          disabled={busy || items.length >= 40}
          onClick={() => add("BOOLEAN")}
        >
          ＋ 判断题
        </button>
        {conflict && (
          <button
            className="button button-secondary"
            onClick={async () => {
              await onRefresh();
              choose(target);
            }}
          >
            放弃本地修改并刷新
          </button>
        )}
        <button
          className="button"
          disabled={busy || !local || conflict}
          onClick={() => void save()}
        >
          {busy ? "保存中…" : "保存练习"}
        </button>
      </div>
    </footer>
  );
}
