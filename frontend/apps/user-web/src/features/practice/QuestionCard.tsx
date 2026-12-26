import { CourseMarkdown } from "@project2/ui/course-markdown";
import type { ReactNode } from "react";
import type { Question } from "./api";

type Props = {
  question: Question;
  index: number;
  selection?: number;
  answer?: number;
  onChoose?: (index: number) => void;
  action?: ReactNode;
  footer?: ReactNode;
};
function letter(index: number) {
  return String.fromCharCode(65 + index);
}
function markOption(index: number, choice?: number, answer?: number) {
  if (answer === index) return "correct";
  if (choice !== index) return "none";
  return answer === undefined ? "chosen" : "wrong";
}
function ResultBadge({ correct }: { correct: boolean }) {
  return (
    <span className={correct ? "work-correct" : "work-wrong"}>{correct ? "✓ 正确" : "✕ 错误"}</span>
  );
}
export function QuestionCard({
  question,
  index,
  selection,
  answer,
  onChoose,
  action,
  footer,
}: Props) {
  return (
    <article className="work-question" aria-label={`第 ${index + 1} 题`}>
      <header>
        <h2>第 {index + 1} 题</h2>
        <span className="work-kind">{question.kind === "SINGLE" ? "单选" : "判断"}</span>
        {answer !== undefined && <ResultBadge correct={answer === selection} />}
        {action}
      </header>
      <div className="work-stem">
        <CourseMarkdown markdown={question.stem} references={[]} />
      </div>
      <div
        role={onChoose ? "radiogroup" : "group"}
        className="work-options"
        aria-label={`第 ${index + 1} 题选项`}
      >
        {question.options.map((option, i) => (
          <label key={i} className="work-choice" data-mark={markOption(i, selection, answer)}>
            {onChoose && (
              <input
                type="radio"
                name={`question-${index}`}
                checked={selection === i}
                onChange={() => onChoose(i)}
              />
            )}
            <strong>{letter(i)}</strong>
            <CourseMarkdown markdown={option} references={[]} />
            {answer === i ? (
              <span aria-label="正确答案">✓</span>
            ) : answer !== undefined && i === selection ? (
              <span aria-label="答错">✕</span>
            ) : null}
          </label>
        ))}
      </div>
      {answer !== undefined && selection !== undefined && (
        <footer>
          <p>
            你的答案 <b>{letter(selection)}</b>{" "}
            <span>
              正确答案 <b>{letter(answer)}</b>
            </span>
          </p>
          {footer}
        </footer>
      )}
    </article>
  );
}
