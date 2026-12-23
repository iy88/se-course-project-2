import { formatQaLocatorUnitRef, qaSessionHref, type components } from "@project2/api-client";
import { citationDisplayTitle } from "../qa/citation-labels";
import type { FeedbackDetail } from "./api";

type Question = components["schemas"]["FeedbackQuestion"];

function FeedbackSources({ question }: { question: Question }) {
  const citations = question.citations;
  if (!citations.length) return <p className="panel-hint">暂无可显示的引用资料。</p>;
  return (
    <ul className="feedback-sources">
      {citations.map((source, index) => {
        const title = citationDisplayTitle(source);
        const positions = source.locators.map(({ unitRef, start, end }) => {
          const unit = unitRef.startsWith("file=") ? "整个文件" : formatQaLocatorUnitRef(unitRef);
          return start == null || end == null ? unit : `${unit}（字符位置 ${start}–${end}）`;
        });
        const info = [
          source.courseTitleSnapshot !== question.courseTitle && source.courseTitleSnapshot,
          source.fileNameSnapshot !== title && source.fileNameSnapshot,
          ...positions,
        ].filter(Boolean);
        return (
          <li key={source.ordinal ?? index}>
            {source.ordinal != null && (
              <span className="feedback-source-number">[{source.ordinal}]</span>
            )}
            <div>
              <strong>{title}</strong>
              {info.length > 0 && <p>{info.join(" · ")}</p>}
            </div>
          </li>
        );
      })}
    </ul>
  );
}

function QuestionTarget({ question, targeted }: { question: Question; targeted: boolean }) {
  const path = [question.courseTitle, question.sectionTitle, question.materialTitle].filter(
    Boolean,
  );
  return (
    <>
      {path.length > 0 && (
        <div className="feedback-target">
          <span className="feedback-target-type">问答来源</span>
          <p className="feedback-path">{path.join(" / ")}</p>
        </div>
      )}
      <div className="feedback-target">
        <span className="feedback-target-type">原问题</span>
        <p className="feedback-question">{question.question}</p>
      </div>
      <div className="feedback-target">
        <span className="feedback-target-type">回答</span>
        <div className="feedback-answer">
          <span>第 {question.answerVersion} 版回答</span>
          <a href={qaSessionHref(question.sessionId)}>查看原会话</a>
        </div>
      </div>
      <div className="feedback-target">
        <span className="feedback-target-type">{targeted ? "反馈的引用" : "引用资料"}</span>
        <FeedbackSources question={question} />
      </div>
    </>
  );
}

export function FeedbackTarget({ detail, label }: { detail: FeedbackDetail; label: string }) {
  const isQa = detail.targetType === "answer" || detail.targetType === "citation";
  const question = "qaContext" in detail ? detail.qaContext : null;
  const target =
    "targetLabel" in detail
      ? detail.targetLabel
      : "evidence" in detail
        ? detail.evidence[0]?.label
        : null;
  const path = "coursePath" in detail ? detail.coursePath : [];
  const materials = "relatedMaterialTitles" in detail ? detail.relatedMaterialTitles : [];
  if (question)
    return <QuestionTarget question={question} targeted={detail.targetType === "citation"} />;
  return (
    <div className="feedback-target">
      <span className="feedback-target-type">{label}</span>
      <div className="feedback-target-description">
        {path?.length ? <p className="feedback-path">{path.join(" / ")}</p> : null}
        {target && <p className="feedback-question">{target}</p>}
        {isQa && <p className="panel-hint">原问答或引用信息暂不可用。</p>}
        {materials?.length ? <p>关联资料　{materials.join("、")}</p> : null}
      </div>
    </div>
  );
}
