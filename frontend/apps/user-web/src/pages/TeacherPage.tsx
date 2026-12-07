import { useIdentity } from "../identity";
import { accessLevelLabel, qualificationLabel } from "../messages";

export function TeacherPage() {
  const identity = useIdentity();
  const current = identity.data ?? null;
  if (!current) {
    return null;
  }

  return (
    <section className="page">
      <header className="page-head">
        <p className="eyebrow">教师能力</p>
        <h1>教师工作区</h1>
        <p className="lead">
          本页只验证教师能力的路由守卫：没有教师能力的账号会被带回本端可访问入口。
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
          <h2>本轮范围</h2>
          <p className="muted">
            课程与资料功能不在本轮范围；本页用于确认教师能力入口的放行与拦截。
          </p>
        </section>
      </div>
    </section>
  );
}
