import { useIdentity } from "../identity";
import { qualificationLabel } from "../messages";

export function AccountPage() {
  const identity = useIdentity();
  const current = identity.data ?? null;
  if (!current) {
    // The route guard clears guarded content while the identity is unknown or gone.
    return null;
  }

  return (
    <section className="page">
      <header className="page-head">
        <h1>我的空间</h1>
      </header>
      <section className="panel">
        <div className="profile">
          <span className="avatar avatar-lg" aria-hidden="true">
            {current.displayName.slice(0, 1)}
          </span>
          <div className="profile-text">
            <p className="profile-name">{current.displayName}</p>
            <p className="muted">{current.email}</p>
          </div>
        </div>
        {current.teacherQualificationStatus === "NONE" ? null : (
          <dl className="profile-fields">
            <div>
              <dt>教师身份</dt>
              <dd>{qualificationLabel(current.teacherQualificationStatus)}</dd>
            </div>
          </dl>
        )}
      </section>
    </section>
  );
}
