import { useQuery } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { courseAuthoringApi, type PickerMaterialRow } from "./api";
import { courseErrorMessage } from "./messages";
import { NewDraftMaterialForm } from "./NewDraftMaterialForm";

function mediaLabel(mediaType: string): string {
  if (mediaType.startsWith("image/")) return "图片";
  if (mediaType === "application/pdf") return "PDF";
  return "下载";
}

function PickerRows({
  rows,
  busy,
  onChoose,
}: {
  rows: PickerMaterialRow[];
  busy: boolean;
  onChoose: (row: PickerMaterialRow) => void;
}) {
  if (rows.length === 0) return <p className="muted">没有可绑定的资料。</p>;
  return (
    <ul className="picker-list">
      {rows.map((row) => (
        <li key={`${row.materialId}-${row.logicalFileId}`} className="picker-row">
          <div>
            <strong>{row.fileName}</strong>
            <p className="muted">
              {mediaLabel(row.mediaType)} · {row.mediaType}
            </p>
          </div>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy}
            onClick={() => onChoose(row)}
          >
            选择
          </button>
        </li>
      ))}
    </ul>
  );
}

function MaterialModeTabs({
  mode,
  busy,
  onModeChange,
}: {
  mode: "existing" | "new";
  busy: boolean;
  onModeChange: (mode: "existing" | "new") => void;
}) {
  return (
    <div className="actions" role="tablist" aria-label="资料来源">
      <button
        type="button"
        role="tab"
        aria-selected={mode === "existing"}
        className={mode === "existing" ? "button button-sm" : "button button-secondary button-sm"}
        disabled={busy}
        onClick={() => onModeChange("existing")}
      >
        选择已有资料
      </button>
      <button
        type="button"
        role="tab"
        aria-selected={mode === "new"}
        className={mode === "new" ? "button button-sm" : "button button-secondary button-sm"}
        disabled={busy}
        onClick={() => onModeChange("new")}
      >
        新建资料并上传
      </button>
    </div>
  );
}

function ExistingMaterialSection({
  busy,
  keywordInput,
  onKeywordInputChange,
  onSearch,
  isPending,
  isError,
  error,
  rows,
  onRetry,
  onSelect,
}: {
  busy: boolean;
  keywordInput: string;
  onKeywordInputChange: (value: string) => void;
  onSearch: (event: FormEvent<HTMLFormElement>) => void;
  isPending: boolean;
  isError: boolean;
  error: unknown;
  rows: PickerMaterialRow[] | undefined;
  onRetry: () => void;
  onSelect: (row: PickerMaterialRow) => void;
}) {
  return (
    <>
      <form className="inline-form" onSubmit={onSearch}>
        <label className="field field-grow">
          <span>资料名称关键词</span>
          <input
            value={keywordInput}
            onChange={(event) => onKeywordInputChange(event.target.value)}
            placeholder="搜索资料"
            disabled={busy}
          />
        </label>
        <button type="submit" className="button button-secondary button-sm" disabled={busy}>
          查询
        </button>
      </form>
      {isPending ? <p role="status">正在加载可选资料…</p> : null}
      {isError ? (
        <div className="notice notice-error" role="alert">
          {courseErrorMessage(error, "可选资料加载失败，请重试。")}
          <button type="button" className="link-button" onClick={onRetry}>
            重试
          </button>
        </div>
      ) : null}
      {rows ? <PickerRows rows={rows} busy={busy} onChoose={onSelect} /> : null}
    </>
  );
}

export function MaterialPicker({
  courseId,
  contentId,
  draftRevision,
  busy,
  onSelect,
  onClose,
}: {
  courseId: string;
  contentId: string;
  draftRevision: number;
  busy: boolean;
  onSelect: (row: PickerMaterialRow) => void;
  onClose: () => void;
}) {
  const [keywordInput, setKeywordInput] = useState("");
  const [keyword, setKeyword] = useState("");
  const [mode, setMode] = useState<"existing" | "new">("existing");
  const options = useQuery({
    queryKey: [
      "protected",
      "course-authoring",
      "material-options",
      courseId,
      contentId,
      draftRevision,
      keyword,
    ],
    queryFn: () =>
      courseAuthoringApi.listDraftMaterialOptions(courseId, {
        contentId,
        draftRevision,
        keyword: keyword === "" ? undefined : keyword,
        page: 1,
        size: 20,
      }),
    retry: false,
  });

  function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setKeyword(keywordInput.trim());
  }

  return (
    <div className="picker-backdrop">
      <section
        className="picker-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="material-picker-heading"
      >
        <div className="panel-heading">
          <h3 id="material-picker-heading">选择教学资料</h3>
          <button type="button" className="link-button" onClick={onClose} disabled={busy}>
            关闭
          </button>
        </div>
        <p className="muted">从已确认资料中选择可绑定文件（当前草稿版本 {draftRevision}）。</p>
        <MaterialModeTabs mode={mode} busy={busy} onModeChange={setMode} />
        {mode === "new" ? (
          <NewDraftMaterialForm
            courseId={courseId}
            busy={busy}
            onCreated={onSelect}
            onCancel={() => setMode("existing")}
          />
        ) : null}
        {mode === "existing" ? (
          <ExistingMaterialSection
            busy={busy}
            keywordInput={keywordInput}
            onKeywordInputChange={setKeywordInput}
            onSearch={search}
            isPending={options.isPending}
            isError={options.isError}
            error={options.error}
            rows={options.data?.items}
            onRetry={() => void options.refetch()}
            onSelect={onSelect}
          />
        ) : null}
      </section>
    </div>
  );
}
