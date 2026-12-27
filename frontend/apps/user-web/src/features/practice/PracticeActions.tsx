import { qaEntryHref } from "@project2/api-client";
import type { Identity } from "../../identity";
import { sessionIdentity, useSessionState } from "../../session";
import { QuestionIcon } from "../qa/QaEntryLink";
import { practiceHref } from "./navigation";
import { type Target, useFavorite, practiceError, useNotebookChange } from "./api";

export function PracticeLink({ courseId, sectionId }: { courseId: string; sectionId?: string }) {
  const label = sectionId ? "小节练习" : "课程练习";
  return (
    <a className="reading-action" href={practiceHref(courseId, sectionId)} aria-label={label}>
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <path d="M9 5H5v16h14V5h-4M9 3h6v4H9zM8 13l3 3 5-6" />
      </svg>
      {label}
    </a>
  );
}

export function StarIcon({ active = false }: { active?: boolean }) {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path
        fill={active ? "currentColor" : "none"}
        d="m12 2.6 3 6.1 6.7 1-4.85 4.7L18 21l-6-3.15L6 21l1.15-6.6L2.3 9.7l6.7-1Z"
      />
    </svg>
  );
}

export function CourseFavorite({ courseId }: { courseId: string }) {
  const identity = sessionIdentity(useSessionState());
  if (!identity)
    return (
      <a
        className="reading-action"
        aria-label="登录后收藏课程"
        href={`/login?redirect=${encodeURIComponent(location.pathname)}`}
      >
        <StarIcon />
        收藏
      </a>
    );
  return <FavoriteButton identity={identity} courseId={courseId} />;
}

export function FavoriteButton({
  identity,
  courseId,
  paper,
}: {
  identity: Identity;
  courseId: string;
  paper?: { sectionId: string | null; favorite: boolean };
}) {
  const { course, update } = useFavorite(
    identity,
    courseId,
    paper ? { sectionId: paper.sectionId } : undefined,
  );
  const active = paper?.favorite ?? course.data?.saved;
  const label = (active ? "取消收藏" : "收藏") + (paper ? "练习" : "课程");
  const retry = !paper && course.isError;
  return (
    <>
      <button
        type="button"
        className={paper ? "work-action" : "reading-action"}
        aria-pressed={!!active}
        aria-label={retry ? "重试加载收藏" : label}
        title={label}
        disabled={(!paper && course.isPending) || update.isPending}
        onClick={() => (retry ? void course.refetch() : update.mutate(!active))}
      >
        <StarIcon active={active} />
        {retry ? "重试收藏" : active ? "已收藏" : "收藏"}
      </button>
      {update.isError && <span role="alert">{practiceError(update.error)}</span>}
    </>
  );
}

export function AskPractice({ target, index }: { target: Target; index?: number }) {
  const label = index === undefined ? "就整份练习提问" : `就第 ${index + 1} 题提问`;
  const href = qaEntryHref({
    courseId: target.courseId,
    sectionId: target.sectionId ?? undefined,
    practiceVersionId: target.versionId,
    questionIndex: index,
  });
  return (
    <a
      className="work-action"
      aria-label={label}
      title={label}
      href={href}
      target="_blank"
      rel="noopener noreferrer"
    >
      <QuestionIcon />
      {index === undefined ? "整卷提问" : null}
    </a>
  );
}

export function NotebookButton({
  identity,
  mistakeId,
  attemptId,
  index,
}: {
  identity: Identity;
  mistakeId?: string;
  attemptId: string;
  index: number;
}) {
  const change = useNotebookChange(identity);
  return (
    <>
      <button
        type="button"
        className="work-action"
        disabled={change.isPending}
        onClick={() => change.mutate(mistakeId ? { mistakeId } : { attemptId, index })}
      >
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M6 3h14v18H6a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2ZM8 3v18m3-9h6" />
          {!mistakeId && <path d="M14 9v6" />}
        </svg>
        {mistakeId ? "移出错题本" : "加入错题本"}
      </button>
      {change.isError && <span role="alert">{practiceError(change.error)}</span>}
    </>
  );
}
