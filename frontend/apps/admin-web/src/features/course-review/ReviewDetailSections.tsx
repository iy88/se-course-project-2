import { ReviewPractices } from "./ReviewPractices";
import { NavigationIcon } from "@project2/ui/shell";
import { CourseMarkdown } from "@project2/ui/course-markdown";
import type { CourseReviewRequestView, FrozenCourseReviewDetails } from "./api";
import {
  publicationProgressLabels,
  reviewStatusLabels,
  reviewTypeLabels,
  snapshotEventLabel,
  taxonomyStatusLabel,
} from "./labels";
import { formatDateTime } from "../../labels";
import { api } from "../../api";
import { extractionStateLabels, formatFileSize, versionStatusLabels } from "../../material-labels";

export function ReviewBackLink({ onBack }: { onBack: () => void }) {
  return (
    <button type="button" className="back-link" onClick={onBack} aria-label="返回" title="返回">
      <NavigationIcon name="back" />
    </button>
  );
}

export function ReviewRequestMeta({
  request,
  courseName,
}: {
  request: CourseReviewRequestView;
  courseName?: string;
}) {
  return (
    <dl className="detail">
      <div className="detail-row">
        <dt>申请编号</dt>
        <dd>{request.requestId}</dd>
      </div>
      <div className="detail-row">
        <dt>课程</dt>
        <dd>
          <strong>{courseName ?? "课程名称不可用"}</strong>
          <span className="muted">（{request.courseId}）</span>
        </dd>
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
        <dt>发布进度</dt>
        <dd>
          {request.publicationProgress
            ? publicationProgressLabels[request.publicationProgress]
            : "尚未进入发布"}
        </dd>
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
          <dt>{request.status === "REJECTED" ? "驳回理由" : "申请说明"}</dt>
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

export function AttachedMaterialsSection({
  materials,
}: {
  materials: FrozenCourseReviewDetails["attachedMaterials"] | undefined;
}) {
  if (!materials || materials.length === 0) {
    return (
      <section className="review-section" aria-label="随附资料版本">
        <h3>随附资料版本</h3>
        <p className="muted">该申请没有随附资料版本（仅课程变更）。</p>
      </section>
    );
  }
  return (
    <section className="review-section" aria-label="随附资料版本">
      <h3>随附资料版本</h3>
      <ul className="review-reference-list">
        {materials.map((material) => (
          <li key={material.materialVersionId}>
            <strong>{material.materialName}</strong>（第 {material.versionNo} 版 ·{" "}
            {versionStatusLabels[material.materialVersionStatus]}）
            <p className="muted">
              {material.materialUploadState === "CONFIRMED" ? (
                <a
                  className="review-file-preview"
                  title="预览冻结原件"
                  href={api.materials.previewManagedMaterial(
                    material.materialVersionId,
                    material.materialFileId,
                  )}
                  target="_blank"
                  rel="noreferrer"
                >
                  <NavigationIcon name="material" />
                  <span>{material.fileName}</span>
                </a>
              ) : (
                material.fileName
              )}{" "}
              · {formatFileSize(material.sizeBytes)} ·{" "}
              {extractionStateLabels[material.materialExtractionState]} · 版本{" "}
              {material.materialVersionId.slice(0, 8)} · 文件 {material.materialFileId.slice(0, 8)}
            </p>
          </li>
        ))}
      </ul>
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
                ? `${taxonomy.category.name}（${taxonomyStatusLabel(taxonomy.category.status)}）`
                : "未设置"}
            </dd>
          </div>
          <div className="detail-row">
            <dt>标签</dt>
            <dd>
              {taxonomy.tags.length === 0
                ? "未设置"
                : taxonomy.tags
                    .map((tag) => `${tag.name}（${taxonomyStatusLabel(tag.status)}）`)
                    .join("、")}
            </dd>
          </div>
          {taxonomy.renameCategory ? (
            <div className="detail-row">
              <dt>分类改名提案</dt>
              <dd>
                {taxonomy.renameCategory.name}（目录修订{" "}
                {taxonomy.renameCategory.expectedDirectoryRevision}）
                <p className="diff-impact">
                  影响：通过并激活后，所有仍绑定该分类的线上课程都会显示新名称。
                </p>
              </dd>
            </div>
          ) : null}
          {taxonomy.renameTags.map((rename) => (
            <div key={rename.directoryId} className="detail-row">
              <dt>标签改名提案</dt>
              <dd>
                {rename.name}（目录 ID {rename.directoryId}，目录修订{" "}
                {rename.expectedDirectoryRevision}）
                <p className="diff-impact">
                  影响：通过并激活后，所有仍绑定该标签的线上课程都会显示新名称。
                </p>
              </dd>
            </div>
          ))}
        </dl>
      )}
    </section>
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
      <details className="review-previous">
        <summary>
          快照 {previous.snapshotId} · {snapshotEventLabel(previous.event)} ·{" "}
          {formatDateTime(previous.takenAt)}
        </summary>
        <p>
          <strong>{previous.content.name}</strong>
        </p>
        <p className="muted">{previous.content.intro}</p>
        <ReviewPractices content={previous.content} />
        {previous.content.sections.map((section) => (
          <article key={section.sectionId} className="review-section-card">
            <h5>{section.title}</h5>
            <div className="markdown-frame">
              <CourseMarkdown markdown={section.bodyMarkdown} references={section.references} />
            </div>
          </article>
        ))}
        <h4>资料绑定</h4>
        {previous.bindings.length === 0 ? (
          <p className="muted">没有资料绑定。</p>
        ) : (
          <ul className="review-reference-list">
            {previous.bindings.map((binding, index) => (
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
              </li>
            ))}
          </ul>
        )}
      </details>
    </section>
  );
}
