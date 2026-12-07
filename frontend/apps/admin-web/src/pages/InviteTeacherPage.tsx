import { useQuery } from "@tanstack/react-query";
import { useEffect, useState, type FormEvent } from "react";
import type { components } from "@project2/api-client";
import { LoadingScreen, Notice } from "../components/StatusPanel";
import { entryContextQuery } from "../identity";
import { useInviteTeacher, useResendInvitationCode } from "../hooks/use-invitation";
import { apiErrorMessage } from "../messages";

type Invitation = components["schemas"]["TeacherInvitation"];

export function InviteTeacherPage() {
  const entry = useQuery(entryContextQuery);
  const invite = useInviteTeacher();
  const resend = useResendInvitationCode();
  const [email, setEmail] = useState("");
  const [invitation, setInvitation] = useState<Invitation | undefined>(undefined);
  const [cooldown, setCooldown] = useState(0);
  const [error, setError] = useState<unknown>(undefined);
  const [notice, setNotice] = useState<string | undefined>(undefined);

  // The server publishes the remaining cooldown; the page only counts it down for the operator.
  useEffect(() => {
    if (cooldown <= 0) {
      return;
    }
    const timer = window.setTimeout(() => setCooldown((value) => Math.max(0, value - 1)), 1000);
    return () => window.clearTimeout(timer);
  }, [cooldown]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(undefined);
    setNotice(undefined);
    try {
      const created = await invite.mutateAsync(email.trim());
      setInvitation(created);
      setNotice("邀请已发送到该邮箱。");
    } catch (failure) {
      setError(failure);
    }
  }

  async function resendCode() {
    const token = entry.data?.csrfToken;
    setError(undefined);
    setNotice(undefined);
    if (!token) {
      setError(new Error("缺少入口上下文"));
      return;
    }
    try {
      const cooldownResult = await resend.mutateAsync({ email: email.trim(), entryToken: token });
      setCooldown(cooldownResult.resendAfterSeconds);
      setNotice("邀请码已重新发送。");
    } catch (failure) {
      setError(failure);
    }
  }

  if (entry.isPending) {
    return <LoadingScreen label="正在准备邀请…" />;
  }

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>邀请教师</h2>
        <p className="panel-hint">受邀人通过邮件中的邀请码在激活页设置密码。</p>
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
            发送邀请
          </button>
          <button
            type="button"
            className="button"
            disabled={resend.isPending || cooldown > 0 || email.trim() === ""}
            onClick={() => void resendCode()}
          >
            {cooldown > 0 ? `重发（${cooldown} 秒后）` : "重发邀请码"}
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
            <dd>{invitation.status}</dd>
          </div>
          <div className="detail-row">
            <dt>到期时间</dt>
            <dd>{invitation.expiresAt}</dd>
          </div>
        </dl>
      ) : null}
    </section>
  );
}
