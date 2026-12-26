import { useState } from "react";
import type { components } from "@project2/api-client";
import { CourseMarkdown } from "@project2/ui/course-markdown";
import type { FrozenCourseReviewDetails } from "./api";
import type { SnapshotContent } from "./courseDiff";
import "./review-practices.css";

type Item = components["schemas"]["PracticeItem"];
type Paper = components["schemas"]["PracticeDraft"];

function heading(content: SnapshotContent, paper: Paper) {
  if (!paper.sectionId) return "课程练习";
  return content.sections.find((s) => s.sectionId === paper.sectionId)?.title ?? "小节练习";
}

function Question({ item, title }: { item: Item; title: string }) {
  return (
    <article className="review-question">
      <h5>
        {title} · {item.kind === "SINGLE" ? "单选题" : "判断题"}
        <strong>答案 {String.fromCharCode(65 + item.answer)}</strong>
      </h5>
      <CourseMarkdown markdown={item.stem} references={[]} />
      <ol>
        {item.options.map((option, i) => (
          <li key={i} data-answer={i === item.answer}>
            <span>{String.fromCharCode(65 + i)}</span>
            <CourseMarkdown markdown={option} references={[]} />
            {i === item.answer && <strong>标准答案</strong>}
          </li>
        ))}
      </ol>
    </article>
  );
}

function FrozenPaper({ paper, title }: { paper: Paper; title: string }) {
  const [open, setOpen] = useState(false);
  return (
    <details
      className="review-section-card review-paper"
      onToggle={(e) => setOpen(e.currentTarget.open)}
    >
      <summary>
        {title} · {paper.questions.length} 题
      </summary>
      {open &&
        paper.questions.map((item, i) => <Question key={i} item={item} title={`第 ${i + 1} 题`} />)}
    </details>
  );
}

export function ReviewPractices({ content }: { content: SnapshotContent }) {
  if (!content.practices?.length) return null;
  return (
    <>
      <h4>练习与标准答案</h4>
      {content.practices.map((paper) => (
        <FrozenPaper
          key={paper.sectionId ?? "course"}
          paper={paper}
          title={heading(content, paper)}
        />
      ))}
    </>
  );
}

function changedPapers({ previous, candidate }: FrozenCourseReviewDetails) {
  const prior = new Map(previous?.content.practices?.map((paper) => [paper.sectionId, paper]));
  const next = new Map(candidate?.content.practices?.map((paper) => [paper.sectionId, paper]));
  return [...new Set([...prior.keys(), ...next.keys()])].flatMap((id) => {
    const left = prior.get(id);
    const right = next.get(id);
    const count = Math.max(left?.questions.length ?? 0, right?.questions.length ?? 0);
    const changes = Array.from({ length: count }, (_, i) => ({
      index: i,
      before: left?.questions[i],
      after: right?.questions[i],
    })).filter((row) => JSON.stringify(row.before) !== JSON.stringify(row.after));
    const title =
      right && candidate
        ? heading(candidate.content, right)
        : left && previous
          ? heading(previous.content, left)
          : "";
    return changes.length ? [{ id, title, changes }] : [];
  });
}

export function PracticeRevision({ detail }: { detail: FrozenCourseReviewDetails }) {
  return (
    <section className="review-section" aria-label="练习变更">
      <h3>练习变更</h3>
      <p className="muted">本次仅审核练习。课程信息、目录、正文与资料沿用送审时的上线版本。</p>
      {changedPapers(detail).map(({ id, title, changes }) => (
        <section className="review-section-card review-paper" key={id ?? "course"}>
          <h4>
            {title} · {changes.length} 处变更
          </h4>
          {changes.map(({ index, before, after }) => (
            <div className="review-paper-pair" key={index}>
              {before && (
                <Question item={before} title={`第 ${index + 1} 题 · ${after ? "原题" : "删除"}`} />
              )}
              {after && (
                <Question item={after} title={`第 ${index + 1} 题 · ${before ? "送审" : "新增"}`} />
              )}
            </div>
          ))}
        </section>
      ))}
      {detail.candidate && <ReviewPractices content={detail.candidate.content} />}
    </section>
  );
}
