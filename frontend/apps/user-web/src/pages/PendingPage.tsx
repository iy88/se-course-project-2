import { useIdentity } from "../identity";
import { accessLevelLabel, qualificationLabel } from "../messages";

export function PendingPage() {
  const identity = useIdentity();
  const current = identity.data ?? null;
  if (!current) {
    return null;
  }

  return (
    <section className="page">
      <header className="page-head">
        <p className="eyebrow">最低访问入口</p>
        <h1>教师资格待批</h1>
        <p className="lead">
          待批账号只有最低访问入口，不继承学生或教师能力；审批通过后以服务器返回的新身份为准。
        </p>
      </header>
      <div className="detail-grid">
        <section className="card detail-card">
          <h2>当前身份</h2>
          <dl className="detail-list">
            <div>
              <dt>昵称</dt>
              <dd>{current.displayName}</dd>
            </div>
            <div>
              <dt>访问级别</dt>
              <dd>{accessLevelLabel(current.accessLevel)}</dd>
            </div>
            <div>
              <dt>教师资格</dt>
              <dd>{qualificationLabel(current.teacherQualificationStatus)}</dd>
            </div>
          </dl>
        </section>
        <section className="card detail-card">
          <h2>说明</h2>
          <p className="muted">
            待批期间可以使用本页；课程、资料与问答入口在获得教师或学生能力后才会显示。
          </p>
        </section>
      </div>
    </section>
  );
}
