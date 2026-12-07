import { useState } from "react";
import { Qualifications } from "../features/account/qualification";
import { ProfileSettings } from "../features/account/profile";
import { SecuritySettings } from "../features/account/security";
import { sessionIdentity, useSessionState } from "../session";

export function PendingPage() {
  const identity = sessionIdentity(useSessionState());
  const [settingsOpen, setSettingsOpen] = useState(false);
  if (!identity) return null;
  return (
    <section className="page account-page">
      <header className="page-head">
        <h1>{identity.accessLevel === "PENDING_TEACHER" ? "教师资格审核中" : "教师资格"}</h1>
        {identity.accessLevel === "PENDING_TEACHER" ? (
          <p className="lead">审核通过后，你可以进入教师工作区。</p>
        ) : null}
      </header>
      <Qualifications identity={identity} />
      {identity.accessLevel === "PENDING_TEACHER" ? (
        <>
          <button
            className="button button-secondary account-inline-button"
            aria-expanded={settingsOpen}
            aria-controls="pending-account-settings"
            onClick={() => setSettingsOpen(!settingsOpen)}
          >
            账号设置
          </button>
          <div id="pending-account-settings" className="page" hidden={!settingsOpen}>
            {settingsOpen ? (
              <>
                <ProfileSettings identity={identity} />
                <SecuritySettings identity={identity} />
              </>
            ) : null}
          </div>
        </>
      ) : null}
    </section>
  );
}
