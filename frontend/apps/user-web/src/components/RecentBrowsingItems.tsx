import { practiceHref } from "../features/practice/navigation";
import { NavigationIcon } from "@project2/ui/shell";
import { useState } from "react";
import { type BrowseCourseItem } from "../learning/records";
import { CourseMaterialLink } from "./reading/CourseMaterialLink";
import { ReadingLink } from "./reading/ReadingLink";

const visitTimeFormat = new Intl.DateTimeFormat("zh-CN", {
  month: "short",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  timeZone: "Asia/Shanghai",
});

export function VisitTime({ value }: { value: string }) {
  return <time dateTime={value}>{visitTimeFormat.format(new Date(value))}</time>;
}

export function CourseCover({
  cover,
  title,
  className,
}: {
  cover: string | null;
  title: string;
  className?: string;
}) {
  const [failedCover, setFailedCover] = useState<string | null>(null);
  const classes = ["learning-course-cover", className].filter(Boolean).join(" ");
  if (cover === null || failedCover === cover) {
    return (
      <span className={`${classes} learning-course-cover-empty`} aria-hidden="true">
        {title.slice(0, 1)}
      </span>
    );
  }
  return (
    <img
      className={classes}
      src={cover}
      alt=""
      loading="lazy"
      onError={() => setFailedCover(cover)}
    />
  );
}

export function RecentPractice({
  item,
}: {
  item: Pick<BrowseCourseItem, "courseId" | "practice">;
}) {
  const record = item.practice;
  return record ? (
    <a
      className="learning-practice"
      href={practiceHref(item.courseId, record.sectionId, record.attemptId)}
    >
      <NavigationIcon name="tasks" />
      <span>最近练习 · {record.title}</span>
    </a>
  ) : null;
}

export function BrowseItemCard({ item }: { item: BrowseCourseItem }) {
  return (
    <article className="browse-card">
      <div className="browse-card-cover-link">
        <CourseCover cover={item.cover} title={item.title} className="browse-card-cover" />
      </div>
      <div className="browse-card-body">
        <h3 className="browse-card-title">
          <ReadingLink courseId={item.courseId}>{item.title}</ReadingLink>
        </h3>
        <p className="browse-card-section">
          <span className="browse-card-label">最近章节</span>
          {item.section ? (
            <ReadingLink courseId={item.courseId} sectionId={item.section.sectionId}>
              {item.section.title}
            </ReadingLink>
          ) : (
            <span className="muted">暂无最近章节</span>
          )}
        </p>
        <RecentPractice item={item} />
        <footer className="browse-card-footer">
          <div className="browse-card-material-row">
            <span className="browse-card-label">最近资料</span>
            {item.material ? (
              <CourseMaterialLink
                materialId={item.material.materialId}
                courseId={item.courseId}
                className="browse-card-material"
              >
                {item.material.title}
              </CourseMaterialLink>
            ) : (
              <span className="muted">暂无最近资料</span>
            )}
          </div>
          <VisitTime value={item.visitedAt} />
        </footer>
      </div>
    </article>
  );
}

export function BrowsePreviewItem({ item }: { item: BrowseCourseItem }) {
  return (
    <li className="learning-recent-item browse-preview-course">
      <span className="learning-kind">课程</span>
      <div className="learning-recent-title">
        <ReadingLink courseId={item.courseId}>{item.title}</ReadingLink>
        {item.section ? (
          <p className="browse-preview-sub">
            <NavigationIcon name="chapter" />
            <ReadingLink courseId={item.courseId} sectionId={item.section.sectionId}>
              {item.section.title}
            </ReadingLink>
          </p>
        ) : null}
        <RecentPractice item={item} />
        {item.material ? (
          <p className="browse-preview-sub">
            <NavigationIcon name="material" />
            <CourseMaterialLink materialId={item.material.materialId} courseId={item.courseId}>
              {item.material.title}
            </CourseMaterialLink>
          </p>
        ) : null}
      </div>
      <VisitTime value={item.visitedAt} />
    </li>
  );
}
