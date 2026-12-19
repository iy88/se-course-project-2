import { toast } from "@project2/ui/notifications";
import { NavigationIcon } from "@project2/ui/shell";
import { Link, useNavigate } from "@tanstack/react-router";
import { useEffect, useId, useRef, useState, type FormEvent } from "react";
import type { components } from "@project2/api-client";
import { Pagination } from "../components/Pagination";
import { RefreshButton } from "../components/RefreshButton";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import {
  useCancelTeacherInvitation,
  useInviteTeacher,
  useTeacherInvitations,
} from "../hooks/use-invitation";
import { fieldLabels, formatDateTime, invitationStatusLabel } from "../labels";
import { apiErrorMessage } from "../messages";
import { invitationStatuses, pageSizes, type InvitationSearch } from "../search";

type InvitationPage = components["schemas"]["TeacherInvitationViewPage"];
type InvitationStatus = components["schemas"]["TeacherInvitationStatus"];
type TeacherInvitation = components["schemas"]["TeacherInvitation"];

function CancelInvitationDialog({
  invitation,
  onClosed,
}: {
  invitation: TeacherInvitation | null;
  onClosed: () => void;
}) {
  const cancel = useCancelTeacherInvitation();
  const dialog = useRef<HTMLDialogElement>(null);
  const keepButton = useRef<HTMLButtonElement>(null);
  const titleId = useId();
  const descriptionId = useId();

  useEffect(() => {
    if (!invitation) return;
    if (!dialog.current?.open) dialog.current?.showModal();
    keepButton.current?.focus();
  }, [invitation]);

  function confirm() {
    if (!invitation) return;
    cancel.mutate(invitation.invitationId, {
      onSuccess: () => dialog.current?.close(),
    });
  }

  return (
    <dialog
      ref={dialog}
      className="confirm-dialog"
      aria-labelledby={titleId}
      aria-describedby={descriptionId}
      aria-busy={cancel.isPending}
      onCancel={(event) => {
        if (cancel.isPending) event.preventDefault();
      }}
      onClose={onClosed}
    >
      <div className="confirm-dialog-card">
        <h3 id={titleId}>取消教师邀请？</h3>
        <p id={descriptionId}>
          确定取消 {invitation?.email} 的教师邀请吗？取消后旧链接将不能激活或补发。
        </p>
        <div className="confirm-dialog-actions">
          <button
            type="button"
            className="button"
            ref={keepButton}
            disabled={cancel.isPending}
            onClick={() => dialog.current?.close()}
          >
            保持邀请
          </button>
          <button
            type="button"
            className="button button-danger"
            disabled={cancel.isPending}
            onClick={confirm}
          >
            {cancel.isPending ? "正在取消…" : "确认取消"}
          </button>
        </div>
      </div>
    </dialog>
  );
}

function InvitationFilterForm({
  search,
  onApply,
  onRefresh,
}: {
  search: InvitationSearch;
  onApply: (status?: InvitationStatus) => void;
  onRefresh: () => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const value = new FormData(event.currentTarget).get("invitationStatus");
    onApply(
      typeof value === "string" && (invitationStatuses as readonly string[]).includes(value)
        ? (value as InvitationStatus)
        : undefined,
    );
  }

  return (
    <form className="filters" key={search.invitationStatus ?? "ALL"} onSubmit={submit}>
      <label className="field">
        <span>邀请状态</span>
        <select name="invitationStatus" defaultValue={search.invitationStatus ?? ""}>
          <option value="">全部</option>
          {invitationStatuses.map((value) => (
            <option key={value} value={value}>
              {invitationStatusLabel(value)}
            </option>
          ))}
        </select>
      </label>
      <div className="filters-actions">
        <button type="submit" className="button button-primary">
          查询
        </button>
      </div>
      <RefreshButton onClick={onRefresh} />
    </form>
  );
}

function InvitationRows({
  page,
  onPage,
  onSize,
}: {
  page: InvitationPage;
  onPage: (next: number) => void;
  onSize: (next: number) => void;
}) {
  const trigger = useRef<HTMLButtonElement | null>(null);
  const tableRegion = useRef<HTMLDivElement>(null);
  const [cancellation, setCancellation] = useState<TeacherInvitation | null>(null);

  return (
    <>
      <div
        className="table-scroll"
        role="region"
        aria-labelledby="teacher-invitations-caption"
        tabIndex={0}
        ref={tableRegion}
      >
        <table className="table invitation-table">
          <caption id="teacher-invitations-caption" className="visually-hidden">
            教师邀请记录
          </caption>
          <thead>
            <tr>
              <th scope="col">{fieldLabels.email}与操作</th>
              <th scope="col">邀请状态</th>
              <th scope="col">邀请时间</th>
              <th scope="col">到期时间</th>
              <th scope="col">激活时间</th>
            </tr>
          </thead>
          <tbody>
            {page.items.map((invitation) => (
              <tr key={invitation.invitationId}>
                <th scope="row" className="invitation-recipient">
                  <span>{invitation.email}</span>
                  {invitation.acceptedAccountId ? (
                    <Link
                      to="/accounts/$accountId"
                      params={{ accountId: invitation.acceptedAccountId }}
                      className="link-button"
                    >
                      查看账号
                    </Link>
                  ) : invitation.cancellable ? (
                    <button
                      type="button"
                      className="link-button"
                      onClick={(event) => {
                        trigger.current = event.currentTarget;
                        setCancellation(invitation);
                      }}
                    >
                      取消邀请
                    </button>
                  ) : null}
                </th>
                <td>{invitationStatusLabel(invitation.invitationStatus)}</td>
                <td>{formatDateTime(invitation.createdAt)}</td>
                <td>{formatDateTime(invitation.expiresAt)}</td>
                <td>{invitation.acceptedAt ? formatDateTime(invitation.acceptedAt) : "—"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <CancelInvitationDialog
        invitation={cancellation}
        onClosed={() => {
          setCancellation(null);
          if (trigger.current?.isConnected) {
            trigger.current.focus({ preventScroll: true });
          } else {
            tableRegion.current?.focus({ preventScroll: true });
          }
        }}
      />
      <Pagination
        page={page.page}
        size={page.size}
        total={page.total}
        onPage={onPage}
        sizes={pageSizes}
        onSize={onSize}
      />
    </>
  );
}

export function InviteTeacherPage({ search }: { search: InvitationSearch }) {
  const navigate = useNavigate();
  const invite = useInviteTeacher();
  const invitations = useTeacherInvitations(search);
  const [email, setEmail] = useState("");

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    try {
      await invite.mutateAsync(email.trim());
      setEmail("");
      // A 202 means accepted: the invitation mail is delivered asynchronously by the server.
      toast.info("邀请已提交。");
      await navigate({
        to: "/invite-teacher",
        search: { page: 1, size: search.size },
      });
    } catch (failure) {
      toast.error(apiErrorMessage(failure));
    }
  }

  const go = (next: Partial<InvitationSearch>) =>
    void navigate({
      to: "/invite-teacher",
      search: { ...search, ...next },
    });

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>邀请教师</h2>
        <Link
          to="/teacher-applications"
          search={{ page: 1, size: 20, sort: "submittedAt,asc" }}
          className="navigation-icon-link back-link"
          aria-label="返回申请列表"
          title="返回申请列表"
        >
          <NavigationIcon name="back" />
        </Link>
      </div>
      <form className="filters" onSubmit={submit}>
        <label className="field field-wide">
          <span>教师邮箱</span>
          <input
            type="email"
            required
            value={email}
            onChange={(event) => setEmail(event.target.value)}
          />
        </label>
        <div className="filters-actions">
          <button type="submit" className="button button-primary" disabled={invite.isPending}>
            提交邀请
          </button>
        </div>
      </form>
      <h3>邀请记录</h3>
      <InvitationFilterForm
        search={search}
        onApply={(invitationStatus) => go({ invitationStatus, page: 1 })}
        onRefresh={() => void invitations.refetch()}
      />
      {invitations.isPending ? <LoadingScreen label="正在加载邀请记录…" /> : null}
      {invitations.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(invitations.error, "邀请记录加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void invitations.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {invitations.data && invitations.data.items.length === 0 ? (
        <EmptyState>暂无邀请记录。</EmptyState>
      ) : null}
      {invitations.data && invitations.data.items.length > 0 ? (
        <InvitationRows
          page={invitations.data}
          onPage={(page) => go({ page })}
          onSize={(size) => go({ page: 1, size })}
        />
      ) : null}
    </section>
  );
}
