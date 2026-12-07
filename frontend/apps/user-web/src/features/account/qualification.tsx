import { useQuery, useQueryClient, type UseQueryResult } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { useId, useState, type FormEvent } from "react";
import type { components } from "@project2/api-client";
import { api } from "../../api";
import { identityQuery, type Identity } from "../../identity";
import { LoadingScreen, RetryPanel } from "../../components/StatusPanel";
import { accountError, FormProblem, submitValues, useAction, value } from "./form";

type Props = { identity: Identity; showReviewStatus?: boolean };
const pageSize = 10;
const dateFormat = new Intl.DateTimeFormat("zh-CN", { dateStyle: "medium", timeStyle: "short" });
const statuses = { PENDING: "审核中", APPROVED: "已通过", REJECTED: "未通过" };

type Application = components["schemas"]["MyTeacherApplicationView"];
type ApplicationPage = components["schemas"]["MyTeacherApplicationViewPage"];
type HistoryProps = {
  history: UseQueryResult<ApplicationPage>;
  page: number;
  onPage: (page: number) => void;
  showReviewStatus?: boolean;
};

export function Qualifications({ identity, showReviewStatus }: Props) {
  const [page, setPage] = useState(1);
  const root = ["protected", identity.accountId, "qualifications"] as const;
  const client = useQueryClient();
  const navigate = useNavigate();
  const action = useAction();
  const history = useQuery({
    queryKey: [...root, page],
    queryFn: () => api.account.listTeacherApplications({ page, size: pageSize }),
  });
  const canApply =
    identity.accessLevel === "STUDENT" &&
    identity.teacherQualificationStatus !== "PENDING" &&
    identity.teacherQualificationStatus !== "APPROVED" &&
    !history.data?.items.some((item) => item.applicationStatus === "PENDING");

  function submit(event: FormEvent<HTMLFormElement>) {
    const { values, form } = submitValues(event);
    void action.run(
      async () => {
        const statement = value(values, "statement").trim();
        if (statement.length === 0 || [...statement].length > 2000)
          throw new FormProblem("申请说明须为 1–2000 个字符。");
        await api.account.submitTeacherApplication({ statement });
        form.reset();
        setPage(1);
        void client.invalidateQueries({ queryKey: root });
        try {
          const updated = await client.fetchQuery({ ...identityQuery, staleTime: 0 });
          if (updated?.accessLevel === "PENDING_TEACHER")
            await navigate({ to: "/pending", replace: true });
        } catch {
          // The submission already succeeded; the shell reports identity lookup failures.
        }
        return "申请已提交。";
      },
      () => {
        void client.invalidateQueries({ queryKey: root });
      },
    );
  }

  return (
    <>
      {canApply && history.isSuccess ? (
        <ApplicationForm
          action={action}
          onSubmit={submit}
          reapplying={identity.teacherQualificationStatus === "REJECTED"}
        />
      ) : null}
      <ApplicationHistory
        history={history}
        page={page}
        onPage={setPage}
        showReviewStatus={showReviewStatus}
      />
    </>
  );
}

function ApplicationForm({
  action,
  onSubmit,
  reapplying,
}: {
  action: ReturnType<typeof useAction>;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  reapplying: boolean;
}) {
  const label = useId();
  const button = reapplying ? "提交补充申请" : "提交申请";
  return (
    <section className="panel account-panel">
      <h2>{reapplying ? "补充申请" : "申请教师资格"}</h2>
      <form className="form" onSubmit={onSubmit}>
        <div className="field">
          <label htmlFor={label}>申请说明</label>
          <textarea
            id={label}
            name="statement"
            rows={5}
            required
            disabled={action.busy}
            placeholder="介绍你的教学经历和计划开设的课程"
          />
        </div>
        <button className="button account-inline-button" disabled={action.busy}>
          {action.busy ? "正在提交…" : button}
        </button>
      </form>
    </section>
  );
}

function ApplicationHistory({ history, page, onPage, showReviewStatus }: HistoryProps) {
  const result = history.data;
  return (
    <article
      className="panel account-panel"
      aria-labelledby={showReviewStatus ? "account-qualification-title" : "qualification-history"}
    >
      {showReviewStatus ? (
        <>
          <header className="qualification-review-summary">
            <h2 id="account-qualification-title">教师资格审核中</h2>
            <p className="muted">审核通过后，你可以进入教师工作区。</p>
          </header>
          <h3 id="qualification-history">申请记录</h3>
        </>
      ) : (
        <h2 id="qualification-history">申请记录</h2>
      )}
      {history.isPending ? <LoadingScreen label="正在加载申请记录…" /> : null}
      {history.isError ? (
        <RetryPanel
          title="申请记录暂不可用"
          message={accountError(history.error)}
          onRetry={() => void history.refetch()}
          busy={history.isFetching}
        />
      ) : null}
      {result ? <ApplicationRows items={result.items} /> : null}
      {result && result.total > pageSize ? (
        <div className="account-inline-actions">
          <button
            className="button button-secondary"
            disabled={page === 1}
            onClick={() => onPage(page - 1)}
          >
            上一页
          </button>
          <span>第 {page} 页</span>
          <button
            className="button button-secondary"
            disabled={page * pageSize >= result.total}
            onClick={() => onPage(page + 1)}
          >
            下一页
          </button>
        </div>
      ) : null}
    </article>
  );
}

function ApplicationRows({ items }: { items: Application[] }) {
  if (items.length === 0) return <p className="muted">暂无申请记录。</p>;
  return (
    <ul className="qualification-history">
      {items.map((item) => (
        <li key={item.applicationId}>
          <div className="application-heading">
            <span className="tag">{statuses[item.applicationStatus]}</span>
            <time dateTime={item.submittedAt} className="muted">
              {dateFormat.format(new Date(item.submittedAt))}
            </time>
          </div>
          <p>{item.statement}</p>
          {item.rejectionReason ? (
            <p className="application-reason">
              <strong>未通过原因：</strong>
              {item.rejectionReason}
            </p>
          ) : null}
        </li>
      ))}
    </ul>
  );
}
