import type { Result } from "./api";

export function jump(index: number) {
  const node = document.getElementById(`task-${index}`);
  node?.focus({ preventScroll: true });
  node?.scrollIntoView({ block: "start" });
}
function answerMark(index: number, choices: number[], result?: Result) {
  if (result) return result.questions[index]?.answer === choices[index] ? "correct" : "wrong";
  return typeof choices[index] === "number" ? "chosen" : "none";
}
export function AnswerGuide({
  choices,
  total,
  result,
  children,
}: {
  choices: number[];
  total: number;
  result?: Result;
  children: React.ReactNode;
}) {
  const done = choices.filter(Number.isInteger).length;
  const correct = result?.summary.correctCount;
  return (
    <aside className="work-guide">
      {correct != null ? (
        <div className="work-counts" role="status">
          <span className="work-correct">
            正确 <b>{correct}</b>
          </span>
          <span className="work-wrong">
            错误 <b>{total - correct}</b>
          </span>
        </div>
      ) : (
        <>
          <h2>
            答题进度{" "}
            <span>
              {done} / {total}
            </span>
          </h2>
          <progress max={total} value={done} aria-label="已答题数" />
        </>
      )}
      <nav aria-label="答题卡">
        {Array.from({ length: total }, (_, i) => {
          const status = answerMark(i, choices, result);
          const label = { chosen: "已作答", none: "未作答", correct: "正确", wrong: "错误" }[
            status
          ];
          return (
            <button
              type="button"
              key={i}
              data-mark={status}
              aria-label={`第 ${i + 1} 题，${label}`}
              onClick={() => jump(i)}
            >
              {i + 1}
            </button>
          );
        })}
      </nav>
      {children}
      <a href="/practice-history">练习记录</a>
    </aside>
  );
}
