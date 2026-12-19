import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { LoadingScreen, RetryPanel } from "../../components/StatusPanel";
import type { CourseDraftView } from "./api";
import { BindingsPanel } from "./BindingsPanel";
import { courseErrorMessage } from "./messages";
import { MetadataEditor } from "./MetadataEditor";
import { ReviewPanel } from "./ReviewPanel";
import { StructureEditor } from "./StructureEditor";
import { TaxonomyEditor } from "./TaxonomyEditor";
import { useCourseDraft } from "./useCourseDraft";

export const draftTabIds = ["metadata", "structure", "taxonomy", "bindings", "review"] as const;
export type DraftTab = (typeof draftTabIds)[number];

export function isDraftTab(value: unknown): value is DraftTab {
  return typeof value === "string" && (draftTabIds as readonly string[]).includes(value);
}

const tabs: { id: DraftTab; label: string }[] = [
  { id: "metadata", label: "课程信息" },
  { id: "structure", label: "目录结构" },
  { id: "taxonomy", label: "分类与标签" },
  { id: "bindings", label: "资料绑定" },
  { id: "review", label: "审核与发布" },
];

function DraftHeader({
  courseId,
  draft,
  currentRevision,
  firstSectionId,
  onBack,
}: {
  courseId: string;
  draft: CourseDraftView;
  currentRevision: number;
  firstSectionId: string | undefined;
  onBack?: () => void;
}) {
  return (
    <div className="panel-heading">
      <div>
        <h2>{draft.name}</h2>
        <p className="muted">
          维护人：{draft.maintainers.map((item) => item.displayName).join("、") || "暂无"}
          {" · "}
          {draft.published ? "已上线" : "尚未上线"}
          {" · 草稿版本 "}
          {currentRevision}
        </p>
      </div>
      <div className="actions">
        {firstSectionId ? (
          <Link
            to="/teacher/courses/$courseId/sections/$sectionId"
            params={{ courseId, sectionId: firstSectionId }}
            className="button button-sm"
          >
            小节正文
          </Link>
        ) : (
          <Link
            to="/teacher/courses/$courseId/sections"
            params={{ courseId }}
            className="button button-sm"
          >
            小节正文
          </Link>
        )}
        {onBack ? (
          <button
            type="button"
            className="navigation-icon-link button button-secondary button-sm"
            onClick={onBack}
            aria-label="返回课程列表"
            title="返回课程列表"
          >
            <NavigationIcon name="back" />
          </button>
        ) : null}
      </div>
    </div>
  );
}

function DraftTabs({ tab, onTabChange }: { tab: DraftTab; onTabChange: (tab: DraftTab) => void }) {
  return (
    <div className="tab-bar" role="tablist" aria-label="课程编辑">
      {tabs.map((item) => (
        <button
          key={item.id}
          type="button"
          role="tab"
          aria-selected={tab === item.id}
          className={tab === item.id ? "tab-button is-active" : "tab-button"}
          onClick={() => onTabChange(item.id)}
        >
          {item.label}
        </button>
      ))}
    </div>
  );
}

function DraftPanels({
  courseId,
  draft,
  revision,
  currentRevision,
  tab,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number | null;
  currentRevision: number;
  tab: DraftTab;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  return (
    <>
      <div role="tabpanel" hidden={tab !== "metadata"}>
        {tab === "metadata" || revision !== null ? (
          <MetadataEditor
            courseId={courseId}
            draft={draft}
            revision={currentRevision}
            onSaved={onSaved}
            onRefresh={onRefresh}
          />
        ) : null}
      </div>
      <div role="tabpanel" hidden={tab !== "structure"}>
        <StructureEditor
          courseId={courseId}
          draft={draft}
          revision={currentRevision}
          onSaved={onSaved}
          onRefresh={onRefresh}
        />
      </div>
      <div role="tabpanel" hidden={tab !== "taxonomy"}>
        <TaxonomyEditor
          courseId={courseId}
          revision={currentRevision}
          active={tab === "taxonomy"}
          onSaved={onSaved}
          onRefresh={onRefresh}
        />
      </div>
      <div role="tabpanel" hidden={tab !== "bindings"}>
        <BindingsPanel
          courseId={courseId}
          draft={draft}
          revision={currentRevision}
          onSaved={onSaved}
          onRefresh={onRefresh}
        />
      </div>
      <div role="tabpanel" hidden={tab !== "review"}>
        <ReviewPanel
          courseId={courseId}
          draft={draft}
          revision={currentRevision}
          onRefresh={onRefresh}
        />
      </div>
    </>
  );
}

export function CourseDraftEditor({
  courseId,
  tab,
  onTabChange,
  onBack,
}: {
  courseId: string;
  tab: DraftTab;
  onTabChange: (tab: DraftTab) => void;
  onBack?: () => void;
}) {
  const { draftQuery, revision, refreshDraft, saved } = useCourseDraft(courseId);
  const firstSectionId = draftQuery.data?.chapters
    .flatMap((chapter) => chapter.sections)
    .map((section) => section.sectionId)[0];

  if (draftQuery.isPending) {
    return <LoadingScreen label="正在加载课程草稿…" />;
  }

  if (draftQuery.isError) {
    return (
      <RetryPanel
        title="课程草稿加载失败"
        message={courseErrorMessage(draftQuery.error, "课程草稿加载失败，请重试。")}
        onRetry={() => void draftQuery.refetch()}
      />
    );
  }

  const draft = draftQuery.data;
  const currentRevision = revision ?? draft.draftRevision;

  return (
    <div className="draft-editor">
      <DraftHeader
        courseId={courseId}
        draft={draft}
        currentRevision={currentRevision}
        firstSectionId={firstSectionId}
        onBack={onBack}
      />
      <DraftTabs tab={tab} onTabChange={onTabChange} />
      <DraftPanels
        courseId={courseId}
        draft={draft}
        revision={revision}
        currentRevision={currentRevision}
        tab={tab}
        onSaved={saved}
        onRefresh={refreshDraft}
      />
    </div>
  );
}
