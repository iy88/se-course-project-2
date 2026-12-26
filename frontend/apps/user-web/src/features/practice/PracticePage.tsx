import { useState } from "react";
import { courseHref } from "@project2/api-client";
import type { Identity } from "../../identity";
import { sessionIdentity, useSessionState } from "../../session";
import { isResourceId } from "../../reading/api";
import { practiceHref, type PracticeSearch } from "./navigation";
import {
  practiceError,
  useAttempt,
  useGrade,
  usePaper,
  usePaperMistakes,
  type Question,
  type Result,
  type Target,
} from "./api";
import { AskPractice, FavoriteButton, NotebookButton } from "./PracticeActions";
import { QuestionCard } from "./QuestionCard";
import "./practice.css";

type PageProps = PracticeSearch & { courseId: string };
type SheetProps = {
  identity: Identity;
  target: Target;
  questions: Question[];
  result?: Result;
  favorite?: boolean;
  latest: boolean;
  available: boolean;
};
function jump(index: number) {
  const node = document.getElementById(`task-${index}`);
  node?.focus({ preventScroll: true });
  node?.scrollIntoView({ block: "start" });
}
function SheetHeading({ identity, target, favorite, latest, result, available }: SheetProps) {
  const { courseId, sectionId, courseName, sectionTitle } = target;
  return (
    <header className="work-heading">
      <nav aria-label="练习来源">
        <a href={courseHref(courseId)}>{courseName}</a>
        {sectionId && (
          <>
            <span> / </span>
            <a href={courseHref(courseId, sectionId)}>{sectionTitle}</a>
          </>
        )}
      </nav>
      <div>
        <h1>{sectionId ? "小节作业" : "课程作业"}</h1>
        {latest && favorite !== undefined && (
          <FavoriteButton identity={identity} courseId={courseId} paper={{ sectionId, favorite }} />
        )}
        {latest && <AskPractice target={target} />}
      </div>
      {result && (
        <p className="muted">
          提交于 {new Date(result.summary.recordedAt).toLocaleString("zh-CN")}
          {available && !latest ? " · 历史版本" : null}
        </p>
      )}
    </header>
  );
}
function answerMark(index: number, choices: number[], result?: Result) {
  if (result) return result.questions[index]?.answer === choices[index] ? "correct" : "wrong";
  return typeof choices[index] === "number" ? "chosen" : "none";
}
function AnswerGuide({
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
function AnswerSheet(props: SheetProps) {
  const { identity, target, result, questions, latest, available } = props;
  const grade = useGrade(identity, target);
  const [answers, setAnswers] = useState<number[]>([]);
  const [missing, setMissing] = useState(false);
  const choices = result?.selections ?? answers;
  const attemptId = result?.summary.attemptId;
  const mistakes = usePaperMistakes(identity, target.versionId, !!attemptId);
  const blank = questions.findIndex((_, i) => choices[i] === undefined);
  function submit() {
    if (blank !== -1) {
      setMissing(true);
      jump(blank);
      return;
    }
    if (grade.isPending) return;
    grade.mutate(choices, {
      onSuccess: ({ summary }) => {
        window.location.replace(practiceHref(target.courseId, target.sectionId, summary.attemptId));
      },
    });
  }
  return (
    <section className="page work-page">
      <SheetHeading {...props} />
      <div className="work-layout">
        <div className="work-questions">
          {questions.map((question, index) => {
            const answer = result?.questions[index]?.answer;
            const mistake = mistakes.data?.find((m) => m.questionIndex === index);
            return (
              <div key={index} id={`task-${index}`} tabIndex={-1}>
                <QuestionCard
                  question={question}
                  index={index}
                  selection={choices[index]}
                  answer={answer}
                  action={latest ? <AskPractice target={target} index={index} /> : null}
                  onChoose={
                    result || grade.isPending
                      ? undefined
                      : (value) => {
                          const next = answers.slice();
                          next[index] = value;
                          setAnswers(next);
                        }
                  }
                  footer={
                    attemptId &&
                    answer !== choices[index] &&
                    (mistakes.isError ? (
                      <button className="work-action" onClick={() => void mistakes.refetch()}>
                        重新读取错题本
                      </button>
                    ) : (
                      mistakes.data && (
                        <NotebookButton
                          identity={identity}
                          attemptId={attemptId}
                          mistakeId={mistake?.mistakeId}
                          index={index}
                        />
                      )
                    ))
                  }
                />
              </div>
            );
          })}
        </div>
        <AnswerGuide choices={choices} total={questions.length} result={result}>
          {grade.isError && (
            <p role="alert">
              {practiceError(grade.error)}{" "}
              <a href={practiceHref(target.courseId, target.sectionId)}>重新打开</a>
            </p>
          )}
          {missing && blank !== -1 && <p role="alert">请完成第 {blank + 1} 题。</p>}
          {result ? (
            available && (
              <a className="button" href={practiceHref(target.courseId, target.sectionId)}>
                {latest ? "再练一次" : "打开新版练习"}
              </a>
            )
          ) : (
            <button
              className="button"
              type="button"
              disabled={grade.isPending || grade.isSuccess}
              onClick={submit}
            >
              {grade.isPending ? "正在核对…" : "提交练习"}
            </button>
          )}
        </AnswerGuide>
      </div>
    </section>
  );
}
function SheetQuery({
  identity,
  courseId,
  sectionId,
  attemptId,
}: PageProps & { identity: Identity }) {
  const paper = usePaper(identity, courseId, sectionId);
  const attempt = useAttempt(identity, attemptId);
  const result = attempt.data;
  const target = attemptId ? result?.summary.target : paper.data?.target;
  const questions = result?.questions ?? paper.data?.questions;
  if (attemptId ? attempt.isPending : paper.isPending) return <p role="status">正在读取练习…</p>;
  if (
    !target ||
    !questions ||
    target.courseId !== courseId ||
    (target.sectionId ?? undefined) !== sectionId
  ) {
    return (
      <section className="panel" role="alert">
        <h1>无法打开练习</h1>
        <p>{practiceError(attemptId ? attempt.error : paper.error)}</p>
        <a href="/dashboard">返回学习空间</a>
      </section>
    );
  }
  return (
    <AnswerSheet
      key={target.versionId}
      identity={identity}
      result={result}
      questions={questions}
      target={target}
      favorite={paper.data?.favorite}
      available={!!paper.data}
      latest={paper.data?.target.versionId === target.versionId}
    />
  );
}
export function PracticePage(props: PageProps) {
  const identity = sessionIdentity(useSessionState());
  if (!identity) return null;
  if (!isResourceId(props.courseId)) return <p role="alert">练习地址无效。</p>;
  return (
    <SheetQuery
      key={identity.accountId + identity.session.issuedAt}
      identity={identity}
      {...props}
    />
  );
}
