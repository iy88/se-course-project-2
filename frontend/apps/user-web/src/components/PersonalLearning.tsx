import { ApiError } from "@project2/api-client";
import { useState } from "react";
import type { Identity } from "../identity";
import { useLearningRecords } from "../hooks/use-learning-records";
import {
  recentRecords,
  resumePosition,
  type CourseRecord,
  type PersonalRecords,
  type RecentRecord,
} from "../learning/records";
import { ReadingLink } from "./reading/ReadingLink";
import "../learning/records.css";

const dateFormat = new Intl.DateTimeFormat("zh-CN", {
  month: "short",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
});

function VisitTime({ value }: { value: string }) {
  return <time dateTime={value}>{dateFormat.format(new Date(value))}</time>;
}

function ResumeCourse({ course }: { course: CourseRecord }) {
  const position = resumePosition(course);
  return (
    <li className="learning-course">
      <div>
        <h4>{course.title}</h4>
        <p className="muted">{position?.title ?? (position ? "上次浏览的章节" : "课程目录")}</p>
      </div>
      <div className="learning-course-action">
        <VisitTime value={position?.visitedAt ?? course.visitedAt} />
        <ReadingLink courseId={course.courseId} sectionId={position?.sectionId} className="button">
          {position ? "继续学习" : "返回课程目录"}
        </ReadingLink>
      </div>
    </li>
  );
}

function materialHref(materialId: string) {
  const query = new URLSearchParams({ source: "DIRECT_LINK", visitId: crypto.randomUUID() });
  return `/api/v1/materials/${encodeURIComponent(materialId)}/open?${query}`;
}

function MaterialHistoryLink({ item }: { item: RecentRecord & { materialId: string } }) {
  const [href] = useState(() => materialHref(item.materialId));
  return (
    <a
      href={href}
      target="_blank"
      rel="noopener noreferrer"
      onClick={(event) => {
        event.currentTarget.href = materialHref(item.materialId);
      }}
      onAuxClick={(event) => {
        event.currentTarget.href = materialHref(item.materialId);
      }}
    >
      {item.title}
    </a>
  );
}

function RecentItem({ item }: { item: RecentRecord }) {
  return (
    <li className="learning-recent-item">
      <span className="learning-kind">{item.kind}</span>
      <div className="learning-recent-title">
        {item.courseId ? (
          <ReadingLink courseId={item.courseId} sectionId={item.sectionId}>
            {item.title}
          </ReadingLink>
        ) : item.materialId ? (
          <MaterialHistoryLink item={{ ...item, materialId: item.materialId }} />
        ) : null}
        {item.courseTitle ? <p className="muted">{item.courseTitle}</p> : null}
      </div>
      <VisitTime value={item.visitedAt} />
    </li>
  );
}

function LearningHistory({ records }: { records: PersonalRecords }) {
  const [expanded, setExpanded] = useState(false);
  const recent = recentRecords(records);
  if (recent.length === 0) return <p className="muted">暂无学习记录。</p>;
  return (
    <>
      {records.courses.length > 0 ? (
        <section aria-labelledby="resume-heading">
          <h3 id="resume-heading">继续学习</h3>
          <ul className="learning-courses">
            {records.courses.map((course) => (
              <ResumeCourse key={course.courseId} course={course} />
            ))}
          </ul>
        </section>
      ) : null}
      <section aria-labelledby="recent-heading">
        <h3 id="recent-heading">最近浏览</h3>
        <ul className="learning-recent">
          {(expanded ? recent : recent.slice(0, 8)).map((item) => (
            <RecentItem key={item.key} item={item} />
          ))}
        </ul>
        {recent.length > 8 ? (
          <button
            type="button"
            className="button secondary small"
            aria-expanded={expanded}
            onClick={() => setExpanded(!expanded)}
          >
            {expanded ? "收起记录" : "显示全部记录"}
          </button>
        ) : null}
      </section>
    </>
  );
}

export function PersonalLearning({ identity }: { identity: Identity }) {
  const records = useLearningRecords(identity);
  return (
    <section className="panel personal-learning" aria-labelledby="learning-heading">
      <header className="learning-section-head">
        <h2 id="learning-heading">我的学习</h2>
        <button
          type="button"
          className="button secondary small"
          disabled={records.isFetching}
          onClick={() => void records.refetch()}
        >
          刷新记录
        </button>
      </header>
      {records.isPending ? (
        <p className="muted" role="status">
          正在读取学习记录…
        </p>
      ) : records.isError ? (
        <div className="learning-records-error" role="alert">
          <p>
            {records.error instanceof ApiError && records.error.status === 403
              ? "当前账号无权查看学习记录。"
              : "学习记录暂不可用，请重试。"}
          </p>
          <button type="button" className="button secondary" onClick={() => void records.refetch()}>
            重试学习记录
          </button>
        </div>
      ) : (
        <LearningHistory records={records.data} />
      )}
    </section>
  );
}
