import { sessionIdentity, useSessionState } from "../session";
import { accessLevelLabel, qualificationLabel } from "../messages";

export function AccountPage() {
  const current = sessionIdentity(useSessionState());
  if (!current) {
    // The route guard clears guarded content while the identity is unknown or gone.
    return null;
  }

  return (
    <section className="page">
      <header className="page-head">
        <h1>账号设置</h1>
      </header>
      <section className="panel" aria-labelledby="profile-title">
        <h2 id="profile-title">账号资料</h2>
        <div className="profile">
          <span className="avatar avatar-lg" aria-hidden="true">
            {current.displayName.slice(0, 1)}
          </span>
          <div className="profile-text">
            <p className="profile-name">{current.displayName}</p>
            <p className="muted">{current.email}</p>
          </div>
        </div>
        <dl className="profile-fields">
          <div>
            <dt>账号角色</dt>
            <dd>{accessLevelLabel(current.accessLevel)}</dd>
          </div>
          {current.teacherQualificationStatus === "NONE" ? null : (
            <div>
              <dt>教师资格</dt>
              <dd>{qualificationLabel(current.teacherQualificationStatus)}</dd>
            </div>
          )}
        </dl>
      </section>
    </section>
  );
}
