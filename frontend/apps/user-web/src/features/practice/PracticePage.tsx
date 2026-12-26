import { useEffect, useState } from "react";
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
import { AnswerGuide, jump } from "./AnswerGuide";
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
        <h1>{sectionId ? "小节练习" : "课程练习"}</h1>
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
function useQuestionAnchor(attemptId?: string | null) {
  useEffect(() => {
    const hash = /^#task-(\d{1,2})$/u.exec(window.location.hash);
    if (!hash) return;
    // The requested question mounts only after the attempt has been loaded.
    const frame = requestAnimationFrame(() => jump(Number(hash[1])));
    return () => cancelAnimationFrame(frame);
  }, [attemptId]);
}
function AnswerSheet(props: SheetProps) {
  const { identity, target, result, questions, latest, available } = props;
  const grade = useGrade(identity, target);
  const [answers, setAnswers] = useState<number[]>([]);
  const [missing, setMissing] = useState(false);
  const choices = result?.selections ?? answers;
  const attemptId = result?.summary.attemptId;
  useQuestionAnchor(attemptId);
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
      key={attemptId ?? target.versionId}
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
