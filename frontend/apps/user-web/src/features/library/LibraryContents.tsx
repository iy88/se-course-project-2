import type { ReactNode } from "react";
import { courseHref } from "@project2/api-client";
import { CourseMarkdown } from "@project2/ui/course-markdown";
import { QuestionCard } from "../practice/QuestionCard";
import { NotebookButton, StarIcon } from "../practice/PracticeActions";
import { useFavorite, type Summary, type Mistake, type Target } from "../practice/api";
import { practiceHref } from "../practice/navigation";
import type { Identity } from "../../identity";
import { groups, useMistakes, useRecords, useSavedCourses, type LibraryProps } from "./queries";

function Stamp({ time }: { time: string }) {
  const value = new Date(time);
  return (
    <time dateTime={time} title={value.toLocaleString("zh-CN")}>
      {value.toLocaleString("zh-CN", {
        month: "short",
        day: "numeric",
        hour: "2-digit",
        minute: "2-digit",
        hour12: false,
      })}
    </time>
  );
}
function Collection({
  list,
  compact,
  empty,
  children,
}: {
  list: {
    items: unknown[];
    isPending: boolean;
    isError: boolean;
    isFetchingNextPage: boolean;
    hasNextPage: boolean;
    fetchNextPage: () => Promise<unknown>;
    refetch: () => Promise<unknown>;
  };
  compact?: boolean;
  empty: string;
  children: ReactNode;
}) {
  if (list.isPending)
    return (
      <p role="status" className="muted">
        加载中…
      </p>
    );
  return (
    <>
      {children}
      {list.isError ? (
        <p role="alert">
          加载失败。{" "}
          <button className="work-action" onClick={() => void list.refetch()}>
            重试
          </button>
        </p>
      ) : !list.items.length ? (
        <p className="shelf-empty">{empty}</p>
      ) : null}
      {!compact && list.hasNextPage && (
        <button
          className="button secondary small"
          disabled={list.isFetchingNextPage}
          onClick={() => void list.fetchNextPage()}
        >
          加载更多
        </button>
      )}
    </>
  );
}

function RemoveStar({
  identity,
  courseId,
  target,
}: {
  identity: Identity;
  courseId: string;
  target?: Target;
}) {
  const { update } = useFavorite(
    identity,
    courseId,
    target ? { sectionId: target.sectionId } : undefined,
  );
  const label = target ? "取消收藏练习" : "取消收藏课程";
  return (
    <>
      <button
        className="work-action"
        aria-pressed="true"
        title={label}
        aria-label={label}
        disabled={update.isPending}
        onClick={() => update.mutate(false)}
      >
        <StarIcon active />
      </button>
      {update.isError && <span role="alert">未能取消，请重试。</span>}
    </>
  );
}

export function SavedCourses(props: LibraryProps) {
  const list = useSavedCourses(props);
  return (
    <Collection list={list} compact={props.compact} empty="还没有收藏课程。">
      <div className="shelf-courses">
        {list.items.map((course) => (
          <article key={course.courseId}>
            <header>
              <a href={courseHref(course.courseId)}>{course.name}</a>
              {!props.compact && (
                <RemoveStar identity={props.identity} courseId={course.courseId} />
              )}
            </header>
            {!props.compact && (
              <>
                <p>{course.intro}</p>
                <Stamp time={course.savedAt} />
              </>
            )}
          </article>
        ))}
      </div>
    </Collection>
  );
}
function paperName(target: Target) {
  return target.sectionTitle ? `小节练习 · ${target.sectionTitle}` : "课程练习";
}
function CourseGroup({ target, children }: { target: Target; children: ReactNode }) {
  return (
    <section className="shelf-group">
      <h3>
        <a href={courseHref(target.courseId)}>{target.courseName}</a>
      </h3>
      {children}
    </section>
  );
}
function RecordLine({ item, identity, compact }: { item: Summary } & LibraryProps) {
  const { target, correctCount, total, attemptId } = item;
  return (
    <div className="shelf-record">
      <a href={practiceHref(target.courseId, target.sectionId, attemptId)}>
        <span>{paperName(target)}</span>
        {correctCount !== null ? (
          <span className="shelf-tally">
            <b>正确 {correctCount}</b> · 错误 {total - correctCount}
          </span>
        ) : (
          <span className="muted">{total} 题</span>
        )}
        {!compact && <Stamp time={item.recordedAt} />}
      </a>
      {!compact && !attemptId && (
        <RemoveStar identity={identity} courseId={target.courseId} target={target} />
      )}
    </div>
  );
}
export function PracticeList(props: LibraryProps & { favorites?: boolean }) {
  const list = useRecords(props, !!props.favorites);
  return (
    <Collection
      compact={props.compact}
      list={list}
      empty={props.favorites ? "还没有收藏练习。" : "提交练习后，可以在这里回看每次作答。"}
    >
      {groups(list.items, (item) => item.target.courseId).map(([id, records]) => (
        <CourseGroup key={id} target={records[0].target}>
          {records.map((item) => (
            <RecordLine key={item.attemptId ?? item.target.versionId} item={item} {...props} />
          ))}
        </CourseGroup>
      ))}
    </Collection>
  );
}

function SavedMistake({ item, identity, compact }: { item: Mistake } & LibraryProps) {
  const { attemptId, questionIndex, question, target, selection, mistakeId } = item;
  const href =
    practiceHref(target.courseId, target.sectionId, attemptId) + `#task-${questionIndex}`;
  if (compact)
    return (
      <a className="shelf-snippet" href={href}>
        <span>第 {questionIndex + 1} 题</span>
        <CourseMarkdown markdown={question.stem} references={[]} />
      </a>
    );
  return (
    <QuestionCard
      question={question}
      index={questionIndex}
      selection={selection}
      answer={question.answer}
      action={
        <a href={href} className="work-action">
          查看原卷
        </a>
      }
      footer={
        <>
          <Stamp time={item.addedAt} />
          <NotebookButton
            identity={identity}
            attemptId={attemptId}
            index={questionIndex}
            mistakeId={mistakeId}
          />
        </>
      }
    />
  );
}
export function MistakeList(props: LibraryProps) {
  const list = useMistakes(props);
  return (
    <Collection
      list={list}
      compact={props.compact}
      empty="还没有收录错题。可在提交练习后手动加入。"
    >
      {groups(list.items, (item) => item.target.courseId).map(([courseId, records]) => (
        <CourseGroup key={courseId} target={records[0].target}>
          {groups(records, (item) => item.target.versionId).map(([id, items]) => (
            <section className="shelf-mistakes" key={id}>
              <h4>
                {paperName(items[0].target)}
                <span className="shelf-revision">版本 {items[0].target.contentRevision}</span>
              </h4>
              {[...items]
                .sort((left, right) => left.questionIndex - right.questionIndex)
                .map((item) => (
                  <SavedMistake key={item.mistakeId} item={item} {...props} />
                ))}
            </section>
          ))}
        </CourseGroup>
      ))}
    </Collection>
  );
}
