import { CourseMarkdown } from "@project2/ui/course-markdown";
import type { SnapshotContent } from "./courseDiff";

export function ReviewPractices({ content }: { content: SnapshotContent }) {
  const items = content.practices ?? [];
  if (!items.length) return null;
  return (
    <>
      <h4>练习与标准答案</h4>
      {items.map((paper) => (
        <details key={paper.sectionId ?? "course"} className="review-section-card">
          <summary>
            {paper.sectionId
              ? content.sections.find((s) => s.sectionId === paper.sectionId)?.title
              : "课程作业"}{" "}
            · {paper.questions.length} 题
          </summary>
          {paper.questions.map(({ kind, stem, options, answer }, index) => (
            <article key={index}>
              <h5>
                第 {index + 1} 题 · {kind === "SINGLE" ? "单选题" : "判断题"} · 答案{" "}
                {String.fromCharCode(65 + answer)}
              </h5>
              <CourseMarkdown markdown={stem} references={[]} />
              <ol type="A">
                {options.map((option, i) => (
                  <li key={i}>
                    {i === answer ? <strong>标准答案</strong> : null}
                    <CourseMarkdown markdown={option} references={[]} />
                  </li>
                ))}
              </ol>
            </article>
          ))}
        </details>
      ))}
    </>
  );
}
