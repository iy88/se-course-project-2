import { useQuery } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { courseAuthoringApi, type PickerMaterialRow } from "./api";
import { courseErrorMessage } from "./messages";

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
        <form className="inline-form" onSubmit={search}>
          <label className="field field-grow">
            <span>资料名称关键词</span>
            <input
              value={keywordInput}
              onChange={(event) => setKeywordInput(event.target.value)}
              placeholder="搜索资料"
              disabled={busy}
            />
          </label>
          <button type="submit" className="button button-secondary button-sm" disabled={busy}>
            查询
          </button>
        </form>
        {options.isPending ? <p role="status">正在加载可选资料…</p> : null}
        {options.isError ? (
          <div className="notice notice-error" role="alert">
            {courseErrorMessage(options.error, "可选资料加载失败，请重试。")}
            <button type="button" className="link-button" onClick={() => void options.refetch()}>
              重试
            </button>
          </div>
        ) : null}
        {options.data ? (
          <PickerRows rows={options.data.items} busy={busy} onChoose={onSelect} />
        ) : null}
      </section>
    </div>
  );
}
