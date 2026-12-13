import { useState, type FormEvent } from "react";
import type { FeedbackInboxQuery, FeedbackInboxStage, FeedbackInboxItem } from "../api";
import { FeedbackDetailPanel } from "../components/FeedbackDetailPanel";
import { FeedbackInboxTable } from "../components/FeedbackInboxTable";
import { RefreshButton } from "../components/RefreshButton";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { useFeedbackInbox } from "../hooks/use-feedback";
import { feedbackStageLabels } from "../labels";
import { apiStatusMessage } from "../messages";
import { pageSizes } from "../search";

const stageOptions: readonly FeedbackInboxStage[] = ["pending", "in_progress"];

type FallbackOption = "" | "true" | "false";

const fallbackOptions: readonly { value: FallbackOption; label: string }[] = [
  { value: "", label: "全部" },
  { value: "true", label: "仅管理员兜底" },
  { value: "false", label: "不含管理员兜底" },
];

type Selection = {
  feedbackId: string;
  targetLabel: string;
  pendingTransferRequest: FeedbackInboxItem["pendingTransferRequest"];
};

function stageField(value: FormDataEntryValue | null): FeedbackInboxStage | undefined {
  return typeof value === "string" && (stageOptions as readonly string[]).includes(value)
    ? (value as FeedbackInboxStage)
    : undefined;
}

function fallbackField(value: FormDataEntryValue | null): boolean | undefined {
  if (value === "true") return true;
  if (value === "false") return false;
  return undefined;
}

function FeedbackFilterForm({
  applied,
  formVersion,
  onSubmit,
  onClear,
  onRefresh,
}: {
  applied: FeedbackInboxQuery;
  formVersion: number;
  onSubmit: (values: Pick<FeedbackInboxQuery, "stage" | "fallback">) => void;
  onClear: () => void;
  onRefresh: () => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onSubmit({
      stage: stageField(data.get("stage")),
      fallback: fallbackField(data.get("fallback")),
    });
  }

  const fallbackValue = applied.fallback === undefined ? "" : applied.fallback ? "true" : "false";
  return (
    <form className="filters" key={`${formVersion}:${JSON.stringify(applied)}`} onSubmit={submit}>
      <label className="field">
        <span>阶段</span>
        <select name="stage" defaultValue={applied.stage ?? ""}>
          <option value="">全部</option>
          {stageOptions.map((value) => (
            <option key={value} value={value}>
              {feedbackStageLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>兜底范围</span>
        <select name="fallback" defaultValue={fallbackValue}>
          {fallbackOptions.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </select>
      </label>
      <div className="filters-actions">
        <button type="submit" className="button button-primary">
          查询
        </button>
        <button type="button" className="button" onClick={onClear}>
          清除
        </button>
      </div>
      <RefreshButton onClick={onRefresh} />
    </form>
  );
}

export function FeedbackPage() {
  const [filters, setFilters] = useState<FeedbackInboxQuery>({ page: 1, size: 20 });
  const [requestRevision, setRequestRevision] = useState(0);
  const [formVersion, setFormVersion] = useState(0);
  const [selection, setSelection] = useState<Selection>();
  const inbox = useFeedbackInbox(filters, requestRevision);

  const apply = (values: Pick<FeedbackInboxQuery, "stage" | "fallback">) => {
    setFilters({ ...values, page: 1, size: filters.size });
    // The same filters must still reload, so the request revision is part of the query key.
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
  };

  const clear = () => {
    setFilters({ page: 1, size: filters.size });
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
  };

  const select = (item: FeedbackInboxItem) =>
    setSelection({
      feedbackId: item.feedbackId,
      targetLabel: item.targetLabel,
      pendingTransferRequest: item.pendingTransferRequest,
    });

  return (
    <div className="page-stack">
      <section className="panel">
        <div className="panel-heading">
          <h2>反馈处理</h2>
        </div>
        <p className="panel-hint">
          按阶段和管理员兜底范围筛选，进入详情后分派、记录结论或查看异议。
        </p>
        <FeedbackFilterForm
          applied={filters}
          formVersion={formVersion}
          onSubmit={apply}
          onClear={clear}
          onRefresh={() => setRequestRevision((revision) => revision + 1)}
        />
        {inbox.isPending ? <LoadingScreen label="正在加载反馈列表…" /> : null}
        {inbox.isError ? (
          <div className="notice notice-error" role="alert">
            {apiStatusMessage(inbox.error, "反馈列表加载失败，请重试。")}
            <button type="button" className="link-button" onClick={() => void inbox.refetch()}>
              重试
            </button>
          </div>
        ) : null}
        {inbox.data && inbox.data.items.length === 0 ? (
          <EmptyState>没有符合条件的反馈。</EmptyState>
        ) : null}
        {inbox.data && inbox.data.items.length > 0 ? (
          <FeedbackInboxTable
            page={inbox.data}
            selectedId={selection?.feedbackId}
            onSelect={select}
            onPage={(page) => setFilters({ ...filters, page })}
            onSize={(size) => setFilters({ ...filters, page: 1, size })}
            sizes={pageSizes}
          />
        ) : null}
      </section>
      {selection ? (
        <FeedbackDetailPanel
          key={selection.feedbackId}
          feedbackId={selection.feedbackId}
          targetLabel={selection.targetLabel}
          pendingTransferRequest={selection.pendingTransferRequest}
        />
      ) : (
        <section className="panel">
          <h2>反馈详情</h2>
          <p className="panel-hint">选择一条反馈查看处理详情。</p>
        </section>
      )}
    </div>
  );
}
