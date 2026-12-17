import { Link } from "@tanstack/react-router";
import { CourseWorkbench } from "../features/course-authoring/CourseWorkbench";

export function TeacherPage() {
  return (
    <>
      <CourseWorkbench />
      <section className="page">
        <div className="panel">
          <div className="panel-heading">
            <h2>课程维护待办</h2>
            <Link to="/maintenance" className="button button-secondary button-sm">
              查看维护待办
            </Link>
          </div>
          <p className="panel-hint">处理课程审核要求修改的维护事项，查看处理进展与历史。</p>
        </div>
      </section>
    </>
  );
}
