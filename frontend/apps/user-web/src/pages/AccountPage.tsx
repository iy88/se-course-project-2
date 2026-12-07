import { Discovery } from "../components/Discovery";
import { RecentCourses } from "../components/RecentCourses";
import { sessionIdentity, useSessionState } from "../session";
import { qualificationLabel } from "../messages";

export function AccountPage() {
  const current = sessionIdentity(useSessionState());
  if (!current) {
    // The route guard clears guarded content while the identity is unknown or gone.
    return null;
  }

  return (
    <div className="site-width dashboard">
      <section aria-labelledby="resume-title">
        <h1 id="resume-title">继续学习</h1>
        <p className="section-empty">还没有学习进度。</p>
      </section>
      <RecentCourses />
      <Discovery />
      <section className="dashboard-profile" aria-labelledby="profile-title">
        <h2 id="profile-title">我的空间</h2>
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
    </div>
  );
}
