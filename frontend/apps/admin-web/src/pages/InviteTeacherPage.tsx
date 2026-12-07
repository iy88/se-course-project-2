import { useState, type FormEvent } from "react";
import type { components } from "@project2/api-client";
import { Notice } from "../components/StatusPanel";
import { useInviteTeacher } from "../hooks/use-invitation";
import { formatDateTime, invitationStatusLabel } from "../labels";
import { apiErrorMessage } from "../messages";

type Invitation = components["schemas"]["TeacherInvitation"];

export function InviteTeacherPage() {
  const invite = useInviteTeacher();
  const [email, setEmail] = useState("");
  const [invitation, setInvitation] = useState<Invitation | undefined>(undefined);
  const [error, setError] = useState<unknown>(undefined);
  const [notice, setNotice] = useState<string | undefined>(undefined);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(undefined);
    setNotice(undefined);
    try {
      const created = await invite.mutateAsync(email.trim());
      setInvitation(created);
      // A 202 means accepted: the invitation mail is delivered asynchronously by the server.
      setNotice("邀请已提交。");
    } catch (failure) {
      setError(failure);
    }
  }

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>邀请教师</h2>
        <p className="panel-hint">受邀教师通过邮件链接激活账号；邮件由服务端异步送达。</p>
      </div>
      {notice ? <Notice tone="info">{notice}</Notice> : null}
      {error ? <Notice>{apiErrorMessage(error)}</Notice> : null}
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
      {invitation ? (
        <dl className="detail">
          <div className="detail-row">
            <dt>邀请编号</dt>
            <dd>{invitation.invitationId}</dd>
          </div>
          <div className="detail-row">
            <dt>邀请状态</dt>
            <dd>{invitationStatusLabel(invitation.status)}</dd>
          </div>
          <div className="detail-row">
            <dt>到期时间</dt>
            <dd>{formatDateTime(invitation.expiresAt)}</dd>
          </div>
        </dl>
      ) : null}
    </section>
  );
}
