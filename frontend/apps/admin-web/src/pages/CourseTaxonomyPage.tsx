import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { toast } from "@project2/ui/notifications";
import { useState, type FormEvent } from "react";
import { Pagination } from "../components/Pagination";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import {
  courseReviewApi,
  type CourseTaxonomyAdminUpdate,
  type CourseTaxonomyEntry,
  type CourseTaxonomyEntryPage,
  type CourseTaxonomyKind,
} from "../features/course-review/api";
import { taxonomyStatusLabel } from "../features/course-review/labels";
import {
  courseReviewErrorMessage,
  isCourseReviewConflict,
} from "../features/course-review/messages";
import { protectedQueryKey } from "../identity";

const pageSizes = [10, 20, 50] as const;

type SaveEntry = (entry: CourseTaxonomyEntry, patch: CourseTaxonomyAdminUpdate) => void;

function SortEditor({
  entry,
  busy,
  onSave,
  onCancel,
}: {
  entry: CourseTaxonomyEntry;
  busy: boolean;
  onSave: SaveEntry;
  onCancel: () => void;
}) {
  const [value, setValue] = useState(String(entry.sortOrder));
  const order = Number(value);
  const valid = value !== "" && Number.isInteger(order) && order >= 0 && order <= 2147483647;
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!valid || busy || order === entry.sortOrder) return;
    onSave(entry, { expectedDirectoryRevision: entry.directoryRevision, sortOrder: order });
  }
  return (
    <form
      className="taxonomy-order"
      onSubmit={submit}
      onKeyDown={(event) => {
        if (event.key === "Escape" && !busy) onCancel();
      }}
    >
      <input
        className="sort-input"
        type="number"
        min={0}
        max={2147483647}
        step={1}
        required
        value={value}
        onChange={(event) => setValue(event.target.value)}
        disabled={busy}
        aria-label={entry.name + " 排序值"}
      />
      <button
        type="submit"
        className="link-button"
        disabled={busy || !valid || order === entry.sortOrder}
      >
        确认
      </button>
      <button
        type="button"
        className="link-button taxonomy-cancel"
        disabled={busy}
        onClick={onCancel}
      >
        取消
      </button>
    </form>
  );
}

function TaxonomyRow({
  entry,
  busy,
  editing,
  onEdit,
  onSave,
}: {
  entry: CourseTaxonomyEntry;
  busy: boolean;
  editing: CourseTaxonomyEntry | null;
  onEdit: (entry: CourseTaxonomyEntry | null) => void;
  onSave: SaveEntry;
}) {
  const disabled = entry.status === "DISABLED";
  return (
    <tr>
      <td>{entry.name}</td>
      <td>
        <span className="taxonomy-status" data-status={entry.status}>
          {taxonomyStatusLabel(entry.status)}
        </span>
      </td>
      <td>
        {editing?.id === entry.id ? (
          <SortEditor entry={editing} busy={busy} onSave={onSave} onCancel={() => onEdit(null)} />
        ) : (
          <div className="taxonomy-order">
            <span>{entry.sortOrder}</span>
            <button
              type="button"
              className="link-button"
              disabled={busy}
              onClick={() => onEdit(entry)}
            >
              调整
            </button>
          </div>
        )}
      </td>
      <td>
        <button
          type="button"
          className="link-button"
          disabled={busy || !!editing}
          onClick={() =>
            onSave(entry, {
              expectedDirectoryRevision: entry.directoryRevision,
              disabled: !disabled,
            })
          }
        >
          {disabled ? "启用" : "停用"}
        </button>
      </td>
    </tr>
  );
}

function TaxonomyFilters({
  kind,
  keywordInput,
  onKindChange,
  onKeywordInputChange,
  onApply,
}: {
  kind: CourseTaxonomyKind;
  keywordInput: string;
  onKindChange: (kind: CourseTaxonomyKind) => void;
  onKeywordInputChange: (value: string) => void;
  onApply: (event: FormEvent<HTMLFormElement>) => void;
}) {
  return (
    <div className="taxonomy-filters">
      <div className="taxonomy-switch" role="group" aria-label="目录类型">
        <button
          type="button"
          aria-pressed={kind === "category"}
          onClick={() => onKindChange("category")}
        >
          学科分类
        </button>
        <button type="button" aria-pressed={kind === "tag"} onClick={() => onKindChange("tag")}>
          主题标签
        </button>
      </div>
      <form className="taxonomy-search" role="search" aria-label="搜索目录项" onSubmit={onApply}>
        <input
          type="search"
          aria-label="名称关键词"
          value={keywordInput}
          onChange={(event) => onKeywordInputChange(event.target.value)}
          placeholder="搜索目录项"
        />
        <button type="submit" className="button button-primary">
          查询
        </button>
      </form>
    </div>
  );
}

function TaxonomyResults({
  data,
  editing,
  onEdit,
  busy,
  onSave,
  onPage,
  onSize,
}: {
  data: CourseTaxonomyEntryPage;
  editing: CourseTaxonomyEntry | null;
  onEdit: (entry: CourseTaxonomyEntry | null) => void;
  busy: boolean;
  onSave: SaveEntry;
  onPage: (page: number) => void;
  onSize: (size: number) => void;
}) {
  return (
    <>
      <div className="table-scroll" role="region" aria-label="课程目录项列表" tabIndex={0}>
        <table className="table taxonomy-table">
          <thead>
            <tr>
              <th scope="col">名称</th>
              <th scope="col">状态</th>
              <th scope="col">排序</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {data.items.map((entry) => (
              <TaxonomyRow
                key={entry.id}
                entry={entry}
                busy={busy}
                onSave={onSave}
                editing={editing}
                onEdit={onEdit}
              />
            ))}
          </tbody>
        </table>
      </div>
      <Pagination
        page={data.page}
        size={data.size}
        total={data.total}
        sizes={pageSizes}
        onPage={onPage}
        onSize={onSize}
      />
    </>
  );
}

function useTaxonomyEntries(kind: CourseTaxonomyKind, page: number, size: number, keyword: string) {
  return useQuery({
    queryKey: protectedQueryKey("course-taxonomy", kind, { page, size, keyword }),
    queryFn: () =>
      courseReviewApi.listTaxonomy(kind, {
        page,
        size,
        ...(keyword === "" ? {} : { keyword }),
      }),
    retry: false,
  });
}

export function CourseTaxonomyPage() {
  const queryClient = useQueryClient();
  const [kind, setKind] = useState<CourseTaxonomyKind>("category");
  const [keywordInput, setKeywordInput] = useState("");
  const [keyword, setKeyword] = useState("");
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [editing, setEditing] = useState<CourseTaxonomyEntry | null>(null);
  const [error, setError] = useState("");

  const query = useTaxonomyEntries(kind, page, size, keyword);
  const manage = useMutation({
    mutationFn: ({
      entry,
      patch,
    }: {
      entry: CourseTaxonomyEntry;
      patch: CourseTaxonomyAdminUpdate;
    }) => courseReviewApi.manageTaxonomy(entry.id, kind, patch),
    onSuccess: async (entry) => {
      setEditing(null);
      setError("");
      toast.success(`已更新目录项「${entry.name}」。`);
      await queryClient.invalidateQueries({ queryKey: protectedQueryKey("course-taxonomy") });
    },
    onError: (failure) => {
      setError(courseReviewErrorMessage(failure, "目录项更新失败，请重试。"));
      if (isCourseReviewConflict(failure)) {
        setEditing(null);
        void query.refetch();
      }
    },
  });

  function applyFilter(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setEditing(null);
    setError("");
    setPage(1);
    setKeyword(keywordInput.trim());
  }

  return (
    <section className="panel taxonomy-panel">
      <div className="panel-heading">
        <h2>课程分类与标签</h2>
      </div>
      <p className="panel-hint">已被上线课程引用的目录项无法停用。</p>
      <TaxonomyFilters
        kind={kind}
        keywordInput={keywordInput}
        onKindChange={(next) => {
          if (next === kind) return;
          setEditing(null);
          setError("");
          setKeywordInput("");
          setKeyword("");
          setKind(next);
          setPage(1);
        }}
        onKeywordInputChange={setKeywordInput}
        onApply={applyFilter}
      />
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      {query.isPending ? <LoadingScreen label="正在加载目录项…" /> : null}
      {query.isError ? (
        <div className="notice notice-error" role="alert">
          {courseReviewErrorMessage(query.error, "目录项加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {query.data && query.data.items.length === 0 ? <EmptyState>暂无目录项。</EmptyState> : null}
      {query.data && query.data.items.length > 0 ? (
        <TaxonomyResults
          data={query.data}
          editing={editing}
          onEdit={setEditing}
          busy={manage.isPending || query.isFetching}
          onSave={(target, patch) => manage.mutate({ entry: target, patch })}
          onPage={(next) => {
            setEditing(null);
            setPage(next);
          }}
          onSize={(next) => {
            setEditing(null);
            setSize(next);
            setPage(1);
          }}
        />
      ) : null}
    </section>
  );
}
