import { CourseMarkdown } from "@project2/ui/course-markdown";
import type { FrozenCourseReviewDetails } from "./api";
import type { LineDiffRow, ReviewDiff, SectionDiff } from "./courseDiff";

const sectionKindLabels: Record<SectionDiff["kind"], string> = {
  ADDED: "新增",
  REMOVED: "删除",
  MODIFIED: "已修改",
  UNCHANGED: "无变化",
};

function DiffGroup({ title, items }: { title: string; items: string[] }) {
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
          引用 {reference.referenceId.slice(0, 8)}：{reference.displayMode}（文件{" "}
          {reference.logicalFileId.slice(0, 8)}）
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
      <DiffGroup title="课程信息" items={diff.courseChanges} />
      <DiffGroup title="章节" items={diff.chapterChanges} />
      <DiffGroup
        title="小节与正文"
        items={changedSections.map(
          (section) =>
            `${section.chapterTitle} / ${section.title}：${sectionKindLabels[section.kind]}${
              section.notes.length > 0 ? `（${section.notes.join("；")}）` : ""
            }`,
        )}
      />
      <DiffGroup title="资料绑定" items={diff.bindingChanges} />
      <DiffGroup title="分类与标签" items={diff.taxonomyChanges} />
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
