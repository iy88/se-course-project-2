import { toast } from "@project2/ui/notifications";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useRouterState } from "@tanstack/react-router";
import { ApiError, type components } from "@project2/api-client";
import { useEffect, useState, type FormEvent } from "react";
import { api } from "../api";
import { LoadingScreen } from "../components/StatusPanel";
import { InviteLinkForm } from "../components/InviteLinkForm";
import { entryContextQuery } from "../identity";
import { limitOf } from "../limits";
import { apiErrorMessage } from "../messages";

type EntryContext = components["schemas"]["EntryContext"];

function validToken(token?: string) {
  return token && /^[A-Za-z0-9_-]{43}$/u.test(token) ? token : undefined;
}

function useActivationToken(incomingToken?: string) {
  const navigate = useNavigate();
  const search = useRouterState({
    select: ({ location }) =>
      location.pathname.replace(/\/$/u, "") === "/activate" ? location.searchStr : "",
  });
  const [token, setToken] = useState(() => validToken(incomingToken));

  useEffect(() => {
    if (!search) return;
    setToken(validToken(incomingToken));
    // Remove the credential from browser history; only this page retains it until navigation.
    void navigate({ to: "/activate", search: {}, replace: true, resetScroll: false });
  }, [incomingToken, navigate, search]);

  return token;
}

function FieldError({ id, message }: { id: string; message: string }) {
  return (
    <p id={id} className="notice notice-error" role="alert">
      {message}
    </p>
  );
}

function ActivationForm({
  token,
  entry,
  onResend,
  refreshEntry,
}: {
  token: string;
  entry: EntryContext;
  onResend: () => void;
  refreshEntry: () => void;
}) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const [pending, setPending] = useState(false);
  const [mismatch, setMismatch] = useState(false);
  const [blankName, setBlankName] = useState(false);
  const min = limitOf(entry.limits, "passwordMinLength", 12);
  const max = limitOf(entry.limits, "passwordMaxLength", 256);
  const nameMax = limitOf(entry.limits, "displayNameMaxLength", 64);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const displayName = String(values.get("displayName") ?? "").trim();
    const password = String(values.get("password") ?? "");
    const passwordsDiffer = password !== values.get("confirmPassword");
    setBlankName(!displayName);
    setMismatch(passwordsDiffer);
    if (pending || !displayName || passwordsDiffer) return;
    setPending(true);
    try {
      await api.account.activateInvitation(
        { token, inviteRole: "ADMIN", displayName, password },
        entry.csrfToken,
      );
      await client.invalidateQueries({ queryKey: entryContextQuery.queryKey, refetchType: "none" });
      toast.success("管理员账号已激活，请登录。");
      await navigate({ to: "/sign-in", search: {}, replace: true });
    } catch (failure) {
      if (failure instanceof ApiError && failure.code === "CSRF_INVALID") refreshEntry();
      toast.error(apiErrorMessage(failure));
    } finally {
      setPending(false);
    }
  }

  return (
    <form className="form" aria-label="激活管理员账号" onSubmit={submit}>
      <label className="field">
        <span>昵称</span>
        <input
          name="displayName"
          autoComplete="nickname"
          required
          maxLength={nameMax}
          aria-describedby={blankName ? "activation-name-required" : undefined}
          aria-invalid={blankName}
          onChange={() => setBlankName(false)}
        />
      </label>
      {blankName ? <FieldError id="activation-name-required" message="请填写昵称。" /> : null}
      <label className="field">
        <span>密码</span>
        <input
          name="password"
          type="password"
          autoComplete="new-password"
          required
          minLength={min}
          maxLength={max}
          onChange={() => setMismatch(false)}
        />
      </label>
      <label className="field">
        <span>确认密码</span>
        <input
          name="confirmPassword"
          type="password"
          autoComplete="new-password"
          required
          minLength={min}
          maxLength={max}
          aria-describedby={mismatch ? "activation-password-mismatch" : undefined}
          aria-invalid={mismatch}
          onChange={() => setMismatch(false)}
        />
      </label>
      {mismatch ? (
        <FieldError id="activation-password-mismatch" message="两次输入的密码不一致。" />
      ) : null}
      <button className="button button-primary" type="submit" disabled={pending}>
        {pending ? "正在激活…" : "激活账号"}
      </button>
      <button className="link-button" type="button" disabled={pending} onClick={onResend}>
        重新获取邀请链接
      </button>
    </form>
  );
}

export function AdminActivationPage({ incomingToken }: { incomingToken?: string }) {
  const token = useActivationToken(incomingToken);
  const entry = useQuery(entryContextQuery);
  const [sendLink, setSendLink] = useState(false);
  const [nextRequestAt, setNextRequestAt] = useState(0);
  const activeToken = sendLink ? undefined : token;
  const refreshEntry = () => void entry.refetch();

  return (
    <section className="panel panel-narrow">
      <h2>{activeToken ? "激活管理员账号" : "重新获取管理员邀请链接"}</h2>
      <p className="panel-hint">
        {activeToken ? "设置昵称和密码，即可开通管理员账号。" : "请填写受邀邮箱。"}
      </p>
      {entry.isPending ? (
        <LoadingScreen label="正在准备激活…" />
      ) : entry.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(entry.error, "激活服务暂不可用，请重试。")}
          <button type="button" className="link-button" onClick={refreshEntry}>
            重试
          </button>
        </div>
      ) : activeToken ? (
        <ActivationForm
          token={activeToken}
          entry={entry.data}
          onResend={() => setSendLink(true)}
          refreshEntry={refreshEntry}
        />
      ) : (
        <InviteLinkForm
          entryCsrfToken={entry.data.csrfToken}
          onBack={token ? () => setSendLink(false) : undefined}
          refreshEntry={refreshEntry}
          nextRequestAt={nextRequestAt}
          setNextRequestAt={setNextRequestAt}
        />
      )}
      <div className="actions">
        <Link to="/sign-in" search={{}} className="link">
          返回登录
        </Link>
      </div>
    </section>
  );
}
