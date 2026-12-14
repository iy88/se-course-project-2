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
import { taxonomyStatusLabels } from "../features/course-review/labels";
import {
  courseReviewErrorMessage,
  isCourseReviewConflict,
} from "../features/course-review/messages";
import { protectedQueryKey } from "../identity";

const pageSizes = [10, 20, 50] as const;

function TaxonomyRow({
  entry,
  busy,
  onSave,
}: {
  entry: CourseTaxonomyEntry;
  busy: boolean;
  onSave: (entry: CourseTaxonomyEntry, patch: CourseTaxonomyAdminUpdate) => void;
}) {
  const [sortOrder, setSortOrder] = useState("");
  const disabled = entry.status === "DISABLED";

  function submitSort(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (sortOrder.trim() === "") return;
    const parsed = Number(sortOrder);
    if (!Number.isSafeInteger(parsed)) return;
    onSave(entry, {
      expectedDirectoryRevision: entry.directoryRevision,
      sortOrder: parsed,
    });
    setSortOrder("");
  }

  return (
    <tr>
      <td>{entry.name}</td>
      <td>{taxonomyStatusLabels[entry.status]}</td>
      <td>{entry.directoryRevision}</td>
      <td>
        <div className="actions">
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy}
            onClick={() =>
              onSave(entry, {
                expectedDirectoryRevision: entry.directoryRevision,
                disabled: !disabled,
              })
            }
          >
            {disabled ? "启用" : "停用"}
          </button>
          <form className="inline-form" onSubmit={submitSort}>
            <input
              className="sort-input"
              type="number"
              min={0}
              step={1}
              value={sortOrder}
              onChange={(event) => setSortOrder(event.target.value)}
              disabled={busy || disabled}
              aria-label={`${entry.name} 排序值`}
              placeholder="排序"
            />
            <button
              type="submit"
              className="button button-secondary button-sm"
              disabled={busy || disabled || sortOrder.trim() === ""}
            >
              保存排序
            </button>
          </form>
        </div>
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
    <>
      <div className="filters">
        <label className="field">
          <span>目录类型</span>
          <select
            value={kind}
            onChange={(event) => onKindChange(event.target.value as CourseTaxonomyKind)}
          >
            <option value="category">学科分类</option>
            <option value="tag">主题标签</option>
          </select>
        </label>
      </div>
      <form className="filters" onSubmit={onApply}>
        <label className="field">
          <span>名称关键词</span>
          <input
            value={keywordInput}
            onChange={(event) => onKeywordInputChange(event.target.value)}
            placeholder="搜索目录项"
          />
        </label>
        <div className="filters-actions">
          <button type="submit" className="button button-primary">
            查询
          </button>
        </div>
      </form>
    </>
  );
}

function TaxonomyResults({
  data,
  busy,
  onSave,
  onPage,
  onSize,
}: {
  data: CourseTaxonomyEntryPage;
  busy: boolean;
  onSave: (entry: CourseTaxonomyEntry, patch: CourseTaxonomyAdminUpdate) => void;
  onPage: (page: number) => void;
  onSize: (size: number) => void;
}) {
  return (
    <>
      <div className="table-scroll" role="region" aria-label="课程目录项列表" tabIndex={0}>
        <table className="table">
          <thead>
            <tr>
              <th scope="col">名称</th>
              <th scope="col">状态</th>
              <th scope="col">目录修订</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {data.items.map((entry) => (
              <TaxonomyRow key={entry.id} entry={entry} busy={busy} onSave={onSave} />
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

export function CourseTaxonomyPage() {
  const queryClient = useQueryClient();
  const [kind, setKind] = useState<CourseTaxonomyKind>("category");
  const [keywordInput, setKeywordInput] = useState("");
  const [keyword, setKeyword] = useState("");
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [error, setError] = useState("");

  const query = useQuery({
    queryKey: protectedQueryKey("course-taxonomy", kind, { page, size, keyword }),
    queryFn: () =>
      courseReviewApi.listTaxonomy(kind, {
        page,
        size,
        ...(keyword === "" ? {} : { keyword }),
      }),
    retry: false,
    placeholderData: (previous) => previous,
  });

  const manage = useMutation({
    mutationFn: ({
      entry,
      patch,
    }: {
      entry: CourseTaxonomyEntry;
      patch: CourseTaxonomyAdminUpdate;
    }) => courseReviewApi.manageTaxonomy(entry.id, kind, patch),
    onSuccess: (entry) => {
      setError("");
      toast.success(`已更新目录项「${entry.name}」。`);
      void queryClient.invalidateQueries({ queryKey: protectedQueryKey("course-taxonomy") });
    },
    onError: (failure) => {
      setError(courseReviewErrorMessage(failure, "目录项更新失败，请重试。"));
      if (isCourseReviewConflict(failure)) {
        void query.refetch();
      }
    },
  });

  function applyFilter(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setPage(1);
    setKeyword(keywordInput.trim());
  }

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>课程分类与标签</h2>
      </div>
      <p className="panel-hint">
        管理员可停用或启用目录项，并调整排序；仍被上线课程引用的目录项不能停用。
      </p>
      <TaxonomyFilters
        kind={kind}
        keywordInput={keywordInput}
        onKindChange={(next) => {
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
          busy={manage.isPending}
          onSave={(target, patch) => manage.mutate({ entry: target, patch })}
          onPage={setPage}
          onSize={(next) => {
            setSize(next);
            setPage(1);
          }}
        />
      ) : null}
    </section>
  );
}
