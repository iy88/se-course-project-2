import { ReviewPractices } from "./ReviewPractices";
import { NavigationIcon } from "@project2/ui/shell";
import type { ReactNode } from "react";
import { CourseMarkdown, courseDisplayModeLabel } from "@project2/ui/course-markdown";
import type { FrozenCourseReviewDetails } from "./api";
import type { LineDiffRow, ReviewDiff, SectionDiff, SummaryChange } from "./courseDiff";

const sectionKindLabels: Record<SectionDiff["kind"], string> = {
  ADDED: "新增",
  REMOVED: "删除",
  MODIFIED: "已修改",
  UNCHANGED: "无变化",
};

function DiffGroup({ title, items }: { title: string; items: ReactNode[] }) {
  return (
    <div className="diff-group">
      <h4>{title}</h4>
      {items.length === 0 ? (
        <p className="muted">无变化</p>
      ) : (
        <ul className="diff-list">
          {items.map((item, index) => (
            <li key={`${title}-${index}`}>{item}</li>
          ))}
        </ul>
      )}
    </div>
  );
}

const entityIcons = {
  课程: "course",
  封面: "cover",
  简介: "material",
  主分类: "category",
  标签: "tag",
  章节: "tasks",
  小节: "chapter",
  资料: "material",
  练习: "tasks",
} as const;

function DiffName({ type, name }: { type: keyof typeof entityIcons; name: string }) {
  return (
    <span className="diff-name">
      <span role="img" aria-label={type} title={type}>
        <NavigationIcon name={entityIcons[type]} />
      </span>
      {name}
    </span>
  );
}

function ChangeRow({
  change,
  children,
}: {
  change: Pick<SectionDiff, "kind" | "notes"> | SummaryChange;
  children: ReactNode;
}) {
  return (
    <div className="review-change">
      <span
        className="review-change-kind"
        data-kind={change.kind}
        role="img"
        aria-label={sectionKindLabels[change.kind]}
        title={sectionKindLabels[change.kind]}
      >
        {change.kind === "ADDED" ? "+" : change.kind === "REMOVED" ? "−" : "✎"}
      </span>
      {children}
      {"notes" in change && change.kind === "MODIFIED" && change.notes.length > 0 ? (
        <span className="muted">{change.notes.join("；")}</span>
      ) : null}
    </div>
  );
}

function summaryRow(change: SummaryChange, index: number) {
  return (
    <ChangeRow key={index} change={change}>
      <DiffName type={change.type} name={change.name} />
    </ChangeRow>
  );
}

function BodyLineDiff({ rows }: { rows: LineDiffRow[] }) {
  return (
    <div className="body-diff" role="group" aria-label="正文差异">
      {rows.map((row, index) => (
        <div key={`line-${index}`} className={`body-diff-row is-${row.kind.toLowerCase()}`}>
          <span aria-hidden="true">
            {row.kind === "ADDED" ? "+" : row.kind === "REMOVED" ? "-" : " "}
          </span>
          <code>{row.text === "" ? " " : row.text}</code>
        </div>
      ))}
    </div>
  );
}

function ReferenceList({ section }: { section: SectionDiff["after"] }) {
  if (!section || section.references.length === 0) return null;
  return (
    <ul className="review-reference-list">
      {section.references.map((reference) => (
        <li key={reference.referenceId}>
          引用 {reference.referenceId.slice(0, 8)}：{courseDisplayModeLabel(reference.displayMode)}
          （文件 {reference.logicalFileId.slice(0, 8)}）
        </li>
      ))}
    </ul>
  );
}

function SectionDiffCard({ section }: { section: SectionDiff }) {
  return (
    <article className="review-section-card">
      <h5>
        {section.chapterTitle} / {section.title}
        <span className={`diff-badge is-${section.kind.toLowerCase()}`}>
          {sectionKindLabels[section.kind]}
        </span>
      </h5>
      {section.notes.length > 0 ? (
        <ul className="diff-list">
          {section.notes.map((note, index) => (
            <li key={`note-${index}`}>{note}</li>
          ))}
        </ul>
      ) : null}
      {section.referenceChanges.length > 0 ? (
        <ul className="diff-list">
          {section.referenceChanges.map((change, index) => (
            <li key={`ref-${index}`}>{change}</li>
          ))}
        </ul>
      ) : null}
      {section.after ? (
        <>
          <h6>当前送审正文</h6>
          <div className="markdown-frame">
            <CourseMarkdown
              markdown={section.after.bodyMarkdown}
              references={section.after.references}
            />
          </div>
          <ReferenceList section={section.after} />
        </>
      ) : null}
      {section.bodyChanged && section.bodyRows.length > 0 ? (
        <>
          <h6>正文差异</h6>
          <BodyLineDiff rows={section.bodyRows} />
        </>
      ) : null}
    </article>
  );
}

function orderedSections(diff: ReviewDiff, candidate: FrozenCourseReviewDetails["candidate"]) {
  const chapterOrder = new Map(
    (candidate?.content.chapters ?? []).map((chapter) => [chapter.chapterId, chapter.seq]),
  );
  const sectionOrder = new Map(
    (candidate?.content.sections ?? []).map((section) => [section.sectionId, section.seq]),
  );
  return [...diff.sectionDiffs].sort((left, right) => {
    const leftChapter = left.after ? (chapterOrder.get(left.after.chapterId) ?? 99) : 99;
    const rightChapter = right.after ? (chapterOrder.get(right.after.chapterId) ?? 99) : 99;
    if (leftChapter !== rightChapter) return leftChapter - rightChapter;
    const leftSeq = left.after ? (sectionOrder.get(left.sectionId) ?? 99) : 99;
    const rightSeq = right.after ? (sectionOrder.get(right.sectionId) ?? 99) : 99;
    return leftSeq - rightSeq;
  });
}

function CoverCard({
  title,
  cover,
  emptyText,
}: {
  title: string;
  cover: string | null;
  emptyText: string;
}) {
  return (
    <figure className="review-cover-card">
      <figcaption>{title}</figcaption>
      {cover ? (
        <img className="review-cover-image" src={cover} alt={`${title}课程封面`} />
      ) : (
        <div className="review-cover-empty">{emptyText}</div>
      )}
    </figure>
  );
}

export function ReviewCoverComparison({
  candidate,
  previous,
}: {
  candidate: FrozenCourseReviewDetails["candidate"];
  previous: FrozenCourseReviewDetails["previous"];
}) {
  if (!candidate) return null;
  const current = candidate.content.cover ?? null;
  const old = previous?.content.cover ?? null;
  if (!old && !current) return null;
  return (
    <section className="review-section" aria-label="课程封面对比">
      <h3>课程封面</h3>
      <div className="review-cover-grid">
        {previous ? (
          <CoverCard title="上一正式快照封面" cover={old} emptyText="上一版未设置封面" />
        ) : null}
        <CoverCard
          title="本次送审封面"
          cover={current}
          emptyText={previous && old ? "本次送审已移除封面" : "本次送审未设置封面"}
        />
      </div>
    </section>
  );
}

export function ReviewDiffSummary({ diff }: { diff: ReviewDiff }) {
  const changedSections = diff.sectionDiffs.filter((section) => section.kind !== "UNCHANGED");
  return (
    <section className="review-section" aria-label="送审差异">
      <h3>送审差异</h3>
      {!diff.hasChanges ? <p className="notice">与上一正式快照相比没有差异。</p> : null}
      <DiffGroup title="课程信息" items={diff.courseChanges.map(summaryRow)} />
      <DiffGroup title="章节" items={diff.chapterChanges.map(summaryRow)} />
      <DiffGroup
        title="小节与正文"
        items={changedSections.map((section) => (
          <ChangeRow key={section.sectionId} change={section}>
            <DiffName type="章节" name={section.chapterTitle} />
            <NavigationIcon name="forward" />
            <DiffName type="小节" name={section.title} />
          </ChangeRow>
        ))}
      />
      <DiffGroup
        title="资料绑定"
        items={diff.bindingChanges.map((binding, index) => (
          <ChangeRow key={index} change={binding}>
            {binding.sectionTitle === null ? (
              "课程级"
            ) : (
              <DiffName type="小节" name={binding.sectionTitle} />
            )}
            <NavigationIcon name="forward" />
            <DiffName type="资料" name={binding.materialName} />
          </ChangeRow>
        ))}
      />
      <DiffGroup title="练习" items={diff.practiceChanges.map(summaryRow)} />
      <DiffGroup title="分类与标签" items={diff.taxonomyChanges.map(summaryRow)} />
    </section>
  );
}

export function ReviewCandidateContent({
  candidate,
  diff,
}: {
  candidate: FrozenCourseReviewDetails["candidate"];
  diff: ReviewDiff;
}) {
  if (!candidate) {
    return (
      <section className="review-section" aria-label="送审冻结候选">
        <h3>送审冻结候选</h3>
        <p className="muted">该申请没有送审内容候选（下线申请）。</p>
      </section>
    );
  }
  const sections = orderedSections(diff, candidate);
  return (
    <section className="review-section" aria-label="送审冻结候选">
      <h3>送审冻结候选</h3>
      <div className="candidate-summary">
        <p>
          <strong>{candidate.content.name}</strong>
        </p>
        <p className="muted">{candidate.content.intro}</p>
      </div>
      <ReviewPractices content={candidate.content} />
      <h4>小节正文（安全渲染与差异）</h4>
      {sections.length === 0 ? <p className="muted">没有小节。</p> : null}
      {sections.map((section) => (
        <SectionDiffCard key={section.sectionId} section={section} />
      ))}
      <h4>资料绑定</h4>
      {candidate.bindings.length === 0 ? (
        <p className="muted">没有资料绑定。</p>
      ) : (
        <ul className="review-reference-list">
          {candidate.bindings.map((binding, index) => (
            <li
              key={`${binding.targetType}-${binding.targetId ?? ""}-${binding.materialId}-${index}`}
            >
              {binding.targetType === "COURSE"
                ? "课程级绑定"
                : binding.targetId === null
                  ? "小节绑定（目标小节缺失）"
                  : `小节绑定（${binding.targetId}）`}
              ：{binding.materialName}
              {binding.versionLabel ? `（${binding.versionLabel}）` : ""}
              {" · "}
              {binding.openable ? "可打开" : "当前不可用"}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
