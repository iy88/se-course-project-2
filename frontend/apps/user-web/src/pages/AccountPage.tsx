import { useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { AccountSettings } from "@project2/account-ui";
import { api } from "../api";
import { AccountQuotaPanel } from "../features/account/quota";
import { qualificationStatusLabel, Qualifications } from "../features/account/qualification";
import {
  clearProtectedCaches,
  entryContextQuery,
  identityQuery,
  identityQueryKey,
  publishIdentityEvent,
} from "../identity";
import { sessionIdentity, useSessionState } from "../session";

export function AccountPage() {
  const current = sessionIdentity(useSessionState());
  const client = useQueryClient();
  const navigate = useNavigate();
  if (!current) return null;

  const onIdentityChanged = () => {
    void client.invalidateQueries({ queryKey: identityQuery.queryKey });
  };
  const reauthenticate = async (notice: "password" | "email") => {
    await client.cancelQueries({ queryKey: identityQueryKey });
    client.setQueryData(identityQueryKey, null);
    clearProtectedCaches(client);
    client.removeQueries({ queryKey: entryContextQuery.queryKey });
    publishIdentityEvent({ type: "signed-out", issuedAt: current.session.issuedAt });
    await navigate({ to: "/login", search: { notice, redirect: undefined }, replace: true });
  };

  return (
    <section className="page account-page account-settings-page">
      <header className="page-head">
        <h1>账号设置</h1>
      </header>
      <div className="account-settings-layout">
        <div className="page">
          {current.accessLevel !== "ADMIN" ? <AccountQuotaPanel identity={current} /> : null}
          <AccountSettings
            identity={current}
            accountApi={api.account}
            onIdentityChanged={onIdentityChanged}
            onReauthenticate={reauthenticate}
          />
        </div>
        <aside className="page" aria-labelledby="account-qualification-title">
          {current.teacherQualificationStatus === "PENDING" ||
          current.teacherQualificationStatus === "REJECTED" ? (
            <Qualifications identity={current} showStatus />
          ) : current.teacherQualificationStatus === "APPROVED" ? (
            <section className="panel account-panel">
              <div className="qualification-status-heading">
                <h2 id="account-qualification-title">教师资格</h2>
                <span className="tag">
                  {qualificationStatusLabel(current.teacherQualificationStatus)}
                </span>
              </div>
              <Link
                to="/teacher-qualification-applications"
                className="button button-secondary button-sm account-inline-button"
              >
                申请历史
              </Link>
            </section>
          ) : (
            <section className="panel account-panel">
              <h2 id="account-qualification-title">教师资格</h2>
              <Link to="/teacher-qualification-applications" className="button button-secondary">
                教师资格与申请记录
              </Link>
            </section>
          )}
        </aside>
      </div>
    </section>
  );
}
