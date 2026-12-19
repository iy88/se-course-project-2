import { useState, type FormEvent } from "react";
import { useNavigate, useSearch } from "@tanstack/react-router";
import type { FeedbackInboxQuery, FeedbackInboxStage, FeedbackInboxItem } from "../api";
import { FeedbackDetailPanel } from "../components/FeedbackDetailPanel";
import { FeedbackInboxTable } from "../components/FeedbackInboxTable";
import { RefreshButton } from "../components/RefreshButton";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { useFeedbackInbox } from "../hooks/use-feedback";
import { feedbackStageLabels } from "../labels";
import { apiStatusMessage } from "../messages";
import { pageSizes, parseFeedbackSearch } from "../search";

const stageOptions: readonly FeedbackInboxStage[] = ["pending", "in_progress"];

function stageField(value: FormDataEntryValue | null): FeedbackInboxStage | undefined {
  return typeof value === "string" && (stageOptions as readonly string[]).includes(value)
    ? (value as FeedbackInboxStage)
    : undefined;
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
  onSubmit: (values: Pick<FeedbackInboxQuery, "stage">) => void;
  onClear: () => void;
  onRefresh: () => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onSubmit({
      stage: stageField(data.get("stage")),
    });
  }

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

export function FeedbackPage({ feedbackId }: { feedbackId?: string } = {}) {
  const navigate = useNavigate();
  const filters = parseFeedbackSearch(useSearch({ strict: false }));
  const setFilters = (search: FeedbackInboxQuery) => void navigate({ to: "/feedback", search });
  const [requestRevision, setRequestRevision] = useState(0);
  const [formVersion, setFormVersion] = useState(0);
  const inbox = useFeedbackInbox(filters, requestRevision);
  const selectedItem = feedbackId
    ? inbox.data?.items.find((item) => item.feedbackId === feedbackId)
    : undefined;

  const apply = (values: Pick<FeedbackInboxQuery, "stage">) => {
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

  const select = (item: FeedbackInboxItem) => {
    void navigate({
      to: "/feedback/$feedbackId",
      params: { feedbackId: item.feedbackId },
      search: filters,
    });
  };

  if (feedbackId) {
    return (
      <FeedbackDetailPanel
        key={feedbackId}
        feedbackId={feedbackId}
        targetLabel={selectedItem?.targetLabel}
        pendingTransferRequest={selectedItem?.pendingTransferRequest}
      />
    );
  }

  return (
    <div className="page-stack">
      <section className="panel">
        <div className="panel-heading">
          <h2>反馈处理</h2>
        </div>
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
            onSelect={select}
            onPage={(page) => setFilters({ ...filters, page })}
            onSize={(size) => setFilters({ ...filters, page: 1, size })}
            sizes={pageSizes}
          />
        ) : null}
      </section>
    </div>
  );
}
