import { useIdentity } from "../identity";
import { accessLevelLabel } from "../messages";

export function TeacherPage() {
  const identity = useIdentity();
  const current = identity.data ?? null;
  if (!current) {
    return null;
  }

  return (
    <section className="page">
      <h1>教师工作区</h1>
      <p className="lead">
        本页只验证教师能力的路由守卫：没有教师能力的账号会被带回本端可访问入口。
      </p>
      <dl className="detail-list">
        <div>
          <dt>昵称</dt>
          <dd>{current.displayName}</dd>
        </div>
        <div>
          <dt>访问级别</dt>
          <dd>{accessLevelLabel(current.accessLevel)}</dd>
        </div>
      </dl>
      <p className="muted">课程与资料功能不在本轮范围。</p>
    </section>
  );
}
