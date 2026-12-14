import type { CourseReviewRequestView, FrozenCourseReviewDetails } from "./api";
import { reviewStatusLabels, reviewTypeLabels } from "./labels";
import { formatDateTime } from "../../labels";

type SnapshotContentShape = {
  name: string;
  intro: string;
  chapters: { chapterId: string; seq: number; title: string }[];
  sections: {
    sectionId: string;
    chapterId: string;
    title: string;
    seq: number;
    bodyMarkdown: string;
    references: {
      referenceId: string;
      logicalFileId: string;
      displayMode: "IMAGE" | "PDF" | "DOWNLOAD";
    }[];
  }[];
};

type SnapshotBindingShape = {
  targetType: "COURSE" | "SECTION";
  targetId: string | null;
  materialId: string;
  materialName: string;
  versionLabel: string | null;
  openable: boolean;
};

const displayModeLabels: Record<"IMAGE" | "PDF" | "DOWNLOAD", string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

export function ReviewBackLink({ onBack }: { onBack?: () => void }) {
  return onBack ? (
    <button type="button" className="link-button" onClick={onBack}>
      返回
    </button>
  ) : (
    <a href="/course-review-requests" className="link-button">
      返回
    </a>
  );
}

export function SnapshotView({
  title,
  content,
  bindings,
}: {
  title: string;
  content: SnapshotContentShape;
  bindings: SnapshotBindingShape[];
}) {
  const chapterTitles = new Map(
    content.chapters.map((chapter) => [chapter.chapterId, chapter.title]),
  );
  const orderedSections = [...content.sections].sort(
    (left, right) =>
      left.chapterId.localeCompare(right.chapterId) ||
      left.seq - right.seq ||
      left.sectionId.localeCompare(right.sectionId),
  );
  return (
    <section className="review-section" aria-label={title}>
      <h3>{title}</h3>
      <p>
        <strong>{content.name}</strong>
      </p>
      <p className="muted">{content.intro}</p>
      <h4>目录与正文</h4>
      {orderedSections.length === 0 ? <p className="muted">没有小节。</p> : null}
      {orderedSections.map((section) => (
        <article key={section.sectionId} className="review-section-card">
          <h5>
            {chapterTitles.get(section.chapterId) ?? section.chapterId} / {section.title}
          </h5>
          <pre className="review-markdown">{section.bodyMarkdown}</pre>
          {section.references.length > 0 ? (
            <ul className="review-reference-list">
              {section.references.map((reference) => (
                <li key={reference.referenceId}>
                  引用 {reference.referenceId}：{displayModeLabels[reference.displayMode]}（文件{" "}
                  {reference.logicalFileId}）
                </li>
              ))}
            </ul>
          ) : null}
        </article>
      ))}
      <h4>资料绑定</h4>
      {bindings.length === 0 ? (
        <p className="muted">没有资料绑定。</p>
      ) : (
        <ul className="review-reference-list">
          {bindings.map((binding, index) => (
            <li
              key={`${binding.targetType}-${binding.targetId ?? ""}-${binding.materialId}-${index}`}
            >
              {binding.targetType === "COURSE"
                ? "课程级绑定"
                : `小节绑定（${binding.targetId ?? "未知"}）`}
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

export function TaxonomyView({ detail }: { detail: FrozenCourseReviewDetails }) {
  const taxonomy = detail.taxonomy;
  return (
    <section className="review-section" aria-label="分类与标签">
      <h3>分类与标签</h3>
      {taxonomy === null ? (
        <p className="muted">没有分类与标签信息。</p>
      ) : (
        <dl className="detail">
          <div className="detail-row">
            <dt>主分类</dt>
            <dd>
              {taxonomy.category
                ? `${taxonomy.category.name}（${taxonomy.category.status}）`
                : "未设置"}
            </dd>
          </div>
          <div className="detail-row">
            <dt>标签</dt>
            <dd>
              {taxonomy.tags.length === 0
                ? "未设置"
                : taxonomy.tags.map((tag) => `${tag.name}（${tag.status}）`).join("、")}
            </dd>
          </div>
          {taxonomy.renameCategory ? (
            <div className="detail-row">
              <dt>分类改名提案</dt>
              <dd>
                {taxonomy.renameCategory.name}（目录修订{" "}
                {taxonomy.renameCategory.expectedDirectoryRevision}）
              </dd>
            </div>
          ) : null}
          {taxonomy.renameTags.map((rename) => (
            <div key={rename.directoryId} className="detail-row">
              <dt>标签改名提案</dt>
              <dd>
                {rename.name}（目录 ID {rename.directoryId}，目录修订{" "}
                {rename.expectedDirectoryRevision}）
              </dd>
            </div>
          ))}
        </dl>
      )}
    </section>
  );
}

export function ReviewRequestMeta({ request }: { request: CourseReviewRequestView }) {
  return (
    <dl className="detail">
      <div className="detail-row">
        <dt>申请编号</dt>
        <dd>{request.requestId}</dd>
      </div>
      <div className="detail-row">
        <dt>课程</dt>
        <dd>{request.courseId}</dd>
      </div>
      <div className="detail-row">
        <dt>申请类型</dt>
        <dd>{reviewTypeLabels[request.type]}</dd>
      </div>
      <div className="detail-row">
        <dt>审核状态</dt>
        <dd>{reviewStatusLabels[request.status]}</dd>
      </div>
      <div className="detail-row">
        <dt>目标版本</dt>
        <dd>{request.targetRevision ?? "—"}</dd>
      </div>
      <div className="detail-row">
        <dt>申请人</dt>
        <dd>{request.applicant.displayName}</dd>
      </div>
      <div className="detail-row">
        <dt>提交时间</dt>
        <dd>{formatDateTime(request.submittedAt)}</dd>
      </div>
      {request.reason ? (
        <div className="detail-row">
          <dt>申请说明</dt>
          <dd>{request.reason}</dd>
        </div>
      ) : null}
      {request.decidedAt ? (
        <div className="detail-row">
          <dt>决定时间</dt>
          <dd>{formatDateTime(request.decidedAt)}</dd>
        </div>
      ) : null}
      {request.reviewer ? (
        <div className="detail-row">
          <dt>审核人</dt>
          <dd>{request.reviewer.displayName}</dd>
        </div>
      ) : null}
    </dl>
  );
}

export function FrozenCandidateSection({
  candidate,
}: {
  candidate: FrozenCourseReviewDetails["candidate"];
}) {
  if (!candidate) {
    return (
      <section className="review-section" aria-label="送审冻结候选">
        <h3>送审冻结候选</h3>
        <p className="muted">该申请没有送审内容候选（下线申请）。</p>
      </section>
    );
  }
  return (
    <SnapshotView title="送审冻结候选" content={candidate.content} bindings={candidate.bindings} />
  );
}

export function PreviousSnapshotSection({
  previous,
}: {
  previous: FrozenCourseReviewDetails["previous"];
}) {
  if (!previous) {
    return (
      <section className="review-section" aria-label="上一正式快照">
        <h3>上一正式快照</h3>
        <p className="muted">首发申请没有上一正式快照。</p>
      </section>
    );
  }
  return (
    <section className="review-section" aria-label="上一正式快照">
      <h3>上一正式快照</h3>
      <p className="muted">
        快照 {previous.snapshotId} · {previous.event} · {formatDateTime(previous.takenAt)}
      </p>
      <SnapshotView
        title="上一正式版本内容"
        content={previous.content}
        bindings={previous.bindings}
      />
    </section>
  );
}
