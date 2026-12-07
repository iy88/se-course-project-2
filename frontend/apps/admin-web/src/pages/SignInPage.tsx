import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { useState, type FormEvent } from "react";
import { api } from "../api";
import { LoadingScreen, Notice } from "../components/StatusPanel";
import {
  entryContextQuery,
  identityQueryKey,
  isAdministrator,
  publishIdentityEvent,
} from "../identity";
import { apiErrorMessage } from "../messages";
import { limitOf } from "../limits";

const managementEntries = ["/accounts", "/teacher-applications", "/invite-teacher"] as const;

type ManagementEntry = (typeof managementEntries)[number];

/** Restores only a management entry this SPA knows; anything else falls back to the account list. */
function restoreTarget(requested: string | undefined): ManagementEntry {
  return managementEntries.find((entry) => entry === requested) ?? "/accounts";
}

/** Opens the restored entry with the default list state of that entry. */
function useRestoreNavigation() {
  const navigate = useNavigate();
  return async (target: ManagementEntry) => {
    switch (target) {
      case "/teacher-applications":
        await navigate({
          to: "/teacher-applications",
          search: { page: 1, size: 20, sort: "submittedAt,asc" },
        });
        return;
      case "/invite-teacher":
        await navigate({ to: "/invite-teacher" });
        return;
      default:
        await navigate({ to: "/accounts", search: { page: 1, size: 20, sort: "createdAt,desc" } });
    }
  };
}

export function SignInPage({ redirectTo }: { redirectTo?: string }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const entry = useQuery(entryContextQuery);
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<unknown>(undefined);
  const [submitting, setSubmitting] = useState(false);
  const restore = useRestoreNavigation();

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const context = entry.data;
    if (!context) {
      return;
    }
    setSubmitting(true);
    setError(undefined);
    try {
      const identity = await api.account.signIn({ email, password }, context.csrfToken);
      queryClient.setQueryData(identityQueryKey, identity);
      publishIdentityEvent({ type: "signed-in", issuedAt: identity.session.issuedAt });
      // A signed-in account without the administrator level still cannot open management pages.
      if (!isAdministrator(identity)) {
        await navigate({ to: "/forbidden" });
        return;
      }
      await restore(restoreTarget(redirectTo));
    } catch (failure) {
      setError(failure);
    } finally {
      setSubmitting(false);
    }
  }

  if (entry.isPending) {
    return <LoadingScreen label="正在准备登录…" />;
  }

  return (
    <section className="panel panel-narrow">
      <h2>管理员登录</h2>
      {entry.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(entry.error, "登录入口暂不可用，请重试。")}
          <button type="button" className="link-button" onClick={() => void entry.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {error ? <Notice>{apiErrorMessage(error)}</Notice> : null}
      <form className="form" onSubmit={submit}>
        <label className="field">
          <span>邮箱</span>
          <input
            type="email"
            autoComplete="username"
            required
            value={email}
            onChange={(event) => setEmail(event.target.value)}
          />
        </label>
        <label className="field">
          <span>密码</span>
          <input
            type="password"
            autoComplete="current-password"
            required
            minLength={limitOf(entry.data?.limits, "passwordMinLength", 12)}
            value={password}
            onChange={(event) => setPassword(event.target.value)}
          />
        </label>
        <button type="submit" className="button button-primary" disabled={submitting}>
          登录
        </button>
      </form>
    </section>
  );
}
