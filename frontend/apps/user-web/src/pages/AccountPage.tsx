import { Link } from "@tanstack/react-router";
import { Qualifications } from "../features/account/qualification";
import { ProfileSettings } from "../features/account/profile";
import { SecuritySettings } from "../features/account/security";
import { sessionIdentity, useSessionState } from "../session";

export function AccountPage() {
  const current = sessionIdentity(useSessionState());
  if (!current) return null;

  return (
    <section className="page account-page account-settings-page">
      <header className="page-head">
        <h1>账号设置</h1>
      </header>
      <div className="account-settings-layout">
        <div className="page">
          <ProfileSettings identity={current} />
          <SecuritySettings identity={current} />
        </div>
        <aside className="page" aria-labelledby="account-qualification-title">
          {current.accessLevel === "PENDING_TEACHER" ? (
            <Qualifications identity={current} showReviewStatus />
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
