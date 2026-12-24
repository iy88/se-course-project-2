import { adminFeaturePaths } from "@project2/api-client";
import { toast } from "@project2/ui/notifications";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useRouter } from "@tanstack/react-router";
import { useId, useState, type FormEvent } from "react";
import { api } from "../api";
import { LoadingScreen } from "../components/StatusPanel";
import {
  entryContextQuery,
  identityQueryKey,
  isAdministrator,
  publishIdentityEvent,
} from "../identity";
import { apiErrorMessage } from "../messages";
import { limitOf } from "../limits";
import { parseRestoreTarget, type RestoreTarget } from "../search";

/** Opens the restored management entry, keeping the object and list filters of the address. */
function useRestoreNavigation() {
  const navigate = useNavigate();
  return async (target: RestoreTarget) => {
    switch (target.kind) {
      case "material-detail":
        await navigate({
          to: "/materials/$materialId",
          params: { materialId: target.materialId },
          search: target.search,
        });
        return;
      case "account-detail":
        await navigate({
          to: "/accounts/$accountId",
          params: { accountId: target.accountId },
        });
        return;
      case "applications":
        await navigate({ to: "/teacher-applications", search: target.search });
        return;
      case "application-detail":
        await navigate({
          to: "/teacher-applications/$applicationId",
          params: { applicationId: target.applicationId },
        });
        return;
      case "invite-teacher":
        await navigate({ to: "/invite-teacher", search: target.search });
        return;
      case "courses":
        await navigate({ to: "/courses", search: target.search });
        return;
      case "feedback-detail":
        await navigate({
          to: "/feedback/$feedbackId",
          params: { feedbackId: target.feedbackId },
        });
        return;
      case "maintenance-detail":
        await navigate({
          to: "/maintenance/$itemId",
          params: { itemId: target.itemId },
          search: target.transferId === undefined ? {} : { transferId: target.transferId },
        });
        return;
      default:
        await navigate({ to: "/accounts", search: target.search });
    }
  };
}

export function SignInPage({ redirectTo }: { redirectTo?: string }) {
  const navigate = useNavigate();
  const router = useRouter();
  const queryClient = useQueryClient();
  const entry = useQuery(entryContextQuery);
  const [email, setEmail] = useState("");
  const passwordId = useId();
  const [password, setPassword] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const restore = useRestoreNavigation();

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const context = entry.data;
    if (!context) {
      return;
    }
    setSubmitting(true);
    try {
      const identity = await api.account.signIn({ email, password }, context.csrfToken, () =>
        queryClient.fetchQuery({ ...entryContextQuery, staleTime: 0 }),
      );
      queryClient.setQueryData(identityQueryKey, identity);
      publishIdentityEvent({ type: "signed-in", issuedAt: identity.session.issuedAt });
      // A signed-in account without the administrator level still cannot open management pages.
      if (!isAdministrator(identity)) {
        await navigate({ to: "/forbidden" });
        return;
      }
      const featurePath = adminFeaturePaths.find(
        (path) => redirectTo === path && Object.hasOwn(router.routesByPath, path),
      );
      if (featurePath) {
        await navigate({ href: featurePath });
      } else {
        await restore(parseRestoreTarget(redirectTo));
      }
    } catch (failure) {
      // The failure is announced in the shared floating notice, so the form keeps its values.
      toast.error(apiErrorMessage(failure));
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
        <div className="field">
          <div className="login-password-heading">
            <label htmlFor={passwordId}>密码</label>
            <Link to="/forgot-password" search={{ redirect: redirectTo }}>
              忘记密码？
            </Link>
          </div>
          <input
            id={passwordId}
            type="password"
            autoComplete="current-password"
            required
            minLength={limitOf(entry.data?.limits, "passwordMinLength", 12)}
            value={password}
            onChange={(event) => setPassword(event.target.value)}
          />
        </div>
        <button type="submit" className="button button-primary" disabled={submitting}>
          登录
        </button>
      </form>
    </section>
  );
}
