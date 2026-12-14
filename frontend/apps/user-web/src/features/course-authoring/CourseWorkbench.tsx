import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { LoadingScreen, RetryPanel } from "../../components/StatusPanel";
import { courseAuthoringApi, type CourseAuthoringPage } from "./api";
import { CourseDraftEditor } from "./CourseDraftEditor";
import { courseErrorMessage } from "./messages";

const pageSize = 20;

const dateFormat = new Intl.DateTimeFormat("zh-CN", { dateStyle: "medium", timeStyle: "short" });

function formatDate(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateFormat.format(date);
}

function CreateCourseForm({
  onCreated,
  onCancel,
}: {
  onCreated: (courseId: string) => void;
  onCancel: () => void;
}) {
  const queryClient = useQueryClient();
  const [name, setName] = useState("");
  const [intro, setIntro] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    const trimmedName = name.trim();
    if (trimmedName === "") {
      setError("请填写课程名称。");
      return;
    }
    setBusy(true);
    setError("");
    try {
      const created = await courseAuthoringApi.createCourse({
        name: trimmedName,
        ...(intro.trim() === "" ? {} : { intro: intro.trim() }),
      });
      void queryClient.invalidateQueries({
        queryKey: ["protected", "course-authoring", "courses"],
      });
      onCreated(created.courseId);
    } catch (failure) {
      setError(courseErrorMessage(failure, "创建课程失败，请重试。"));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="panel" aria-labelledby="create-course-heading">
      <h2 id="create-course-heading">创建课程</h2>
      <form className="form" onSubmit={(event) => void submit(event)}>
        <label className="field">
          <span>课程名称</span>
          <input
            value={name}
            onChange={(event) => setName(event.target.value)}
            disabled={busy}
            maxLength={200}
            placeholder="输入课程名称"
          />
        </label>
        <label className="field">
          <span>课程简介（可选）</span>
          <textarea
            rows={3}
            value={intro}
            onChange={(event) => setIntro(event.target.value)}
            disabled={busy}
            placeholder="输入课程简介"
          />
        </label>
        {error ? (
          <p className="notice notice-error" role="alert">
            {error}
          </p>
        ) : null}
        <div className="actions">
          <button type="submit" className="button" disabled={busy}>
            {busy ? "正在创建…" : "创建课程"}
          </button>
          <button
            type="button"
            className="button button-secondary"
            onClick={onCancel}
            disabled={busy}
          >
            取消
          </button>
        </div>
      </form>
    </section>
  );
}

function CourseSearchForm({
  keywordInput,
  onKeywordInputChange,
  onApply,
}: {
  keywordInput: string;
  onKeywordInputChange: (value: string) => void;
  onApply: (event: FormEvent<HTMLFormElement>) => void;
}) {
  return (
    <form className="inline-form" onSubmit={onApply}>
      <label className="field field-grow">
        <span>课程名称关键词</span>
        <input
          value={keywordInput}
          onChange={(event) => onKeywordInputChange(event.target.value)}
          placeholder="搜索我维护的课程"
        />
      </label>
      <button type="submit" className="button button-secondary">
        搜索
      </button>
    </form>
  );
}

function CourseList({
  data,
  page,
  pageCount,
  onOpenCourse,
  onPageChange,
}: {
  data: CourseAuthoringPage;
  page: number;
  pageCount: number;
  onOpenCourse: (courseId: string) => void;
  onPageChange: (update: (current: number) => number) => void;
}) {
  return (
    <>
      <ul className="course-list">
        {data.items.map((course) => (
          <li key={course.courseId} className="course-row">
            <div>
              <h3>{course.name}</h3>
              <p className="muted">
                草稿版本 {course.draftRevision}
                {" · "}
                {course.publishedContentId ? "已上线" : "尚未上线"}
                {" · "}
                更新于 {formatDate(course.updatedAt)}
                {course.openReviewRequestId ? " · 审核中" : ""}
              </p>
            </div>
            <button
              type="button"
              className="button button-secondary button-sm"
              onClick={() => onOpenCourse(course.courseId)}
            >
              编辑课程
            </button>
          </li>
        ))}
      </ul>
      <div className="pagination-simple">
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={page <= 1}
          onClick={() => onPageChange((current) => Math.max(1, current - 1))}
        >
          上一页
        </button>
        <span className="muted">
          第 {page} / {pageCount} 页，共 {data.total} 门课程
        </span>
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={page >= pageCount}
          onClick={() => onPageChange((current) => current + 1)}
        >
          下一页
        </button>
      </div>
    </>
  );
}

export function CourseWorkbench() {
  const [page, setPage] = useState(1);
  const [keywordInput, setKeywordInput] = useState("");
  const [keyword, setKeyword] = useState("");
  const [creating, setCreating] = useState(false);
  const [selectedCourseId, setSelectedCourseId] = useState<string | null>(null);

  const coursesQuery = useQuery({
    queryKey: ["protected", "course-authoring", "courses", page, keyword],
    queryFn: () =>
      courseAuthoringApi.listMyCourses({
        page,
        size: pageSize,
        ...(keyword === "" ? {} : { keyword }),
      }),
    retry: false,
    placeholderData: (previous) => previous,
  });

  function applyFilter(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setPage(1);
    setKeyword(keywordInput.trim());
  }

  if (selectedCourseId) {
    return (
      <section className="page">
        <header className="page-head">
          <h1>教师工作区</h1>
          <p className="lead">管理你负责的课程。</p>
        </header>
        <CourseDraftEditor courseId={selectedCourseId} onBack={() => setSelectedCourseId(null)} />
      </section>
    );
  }

  const pageCount = coursesQuery.data
    ? Math.max(1, Math.ceil(coursesQuery.data.total / coursesQuery.data.size))
    : 1;

  return (
    <section className="page">
      <header className="page-head">
        <h1>教师工作区</h1>
        <p className="lead">管理你负责的课程。</p>
      </header>

      <section className="panel" aria-labelledby="my-courses-heading">
        <div className="panel-heading">
          <h2 id="my-courses-heading">课程</h2>
          {!creating ? (
            <button type="button" className="button button-sm" onClick={() => setCreating(true)}>
              创建课程
            </button>
          ) : null}
        </div>
        <CourseSearchForm
          keywordInput={keywordInput}
          onKeywordInputChange={setKeywordInput}
          onApply={applyFilter}
        />

        {creating ? (
          <CreateCourseForm
            onCreated={(courseId) => {
              setCreating(false);
              setSelectedCourseId(courseId);
            }}
            onCancel={() => setCreating(false)}
          />
        ) : null}

        {coursesQuery.isPending ? <LoadingScreen label="正在加载课程…" /> : null}
        {coursesQuery.isError ? (
          <RetryPanel
            title="课程列表加载失败"
            message={courseErrorMessage(coursesQuery.error, "课程列表加载失败，请重试。")}
            onRetry={() => void coursesQuery.refetch()}
          />
        ) : null}
        {coursesQuery.data && coursesQuery.data.items.length === 0 ? (
          <p className="muted">暂无可管理的课程。</p>
        ) : null}
        {coursesQuery.data && coursesQuery.data.items.length > 0 ? (
          <CourseList
            data={coursesQuery.data}
            page={page}
            pageCount={pageCount}
            onOpenCourse={setSelectedCourseId}
            onPageChange={setPage}
          />
        ) : null}
      </section>
    </section>
  );
}
