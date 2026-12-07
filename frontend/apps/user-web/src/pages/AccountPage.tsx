import { Link } from "@tanstack/react-router";
import { ProfileSettings } from "../features/account/profile";
import { SecuritySettings } from "../features/account/security";
import { sessionIdentity, useSessionState } from "../session";

export function AccountPage() {
  const current = sessionIdentity(useSessionState());
  if (!current) return null;

  return (
    <section className="page account-page">
      <header className="page-head">
        <h1>账号设置</h1>
        <Link to="/qualification">教师资格与申请记录</Link>
      </header>
      <ProfileSettings identity={current} />
      <SecuritySettings identity={current} />
    </section>
  );
}
