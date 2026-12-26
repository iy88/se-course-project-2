import { formatMaintainers } from "./maintainers";
import { NavigationIcon } from "@project2/ui/shell";
import { useCallback, useState } from "react";
import { LoadingScreen, RetryPanel } from "@project2/ui/status-panel";
import type { CourseDraftView } from "./api";
import { BindingsPanel } from "./BindingsPanel";
import { courseErrorMessage } from "./messages";
import { MetadataEditor } from "./MetadataEditor";
import { PracticeEditor } from "./PracticeEditor";
import { ReviewPanel } from "./ReviewPanel";
import { UnsavedChangesDialog, useUnsavedSectionGuard } from "./sectionNavigationGuard";
import { StructureEditor } from "./StructureEditor";
import { TaxonomyEditor } from "./TaxonomyEditor";
import { useCourseDraft } from "./useCourseDraft";

import type { DraftTab } from "./tabs";
const tabs: { id: DraftTab; label: string }[] = [
  { id: "metadata", label: "课程信息" },
  { id: "structure", label: "目录结构" },
  { id: "taxonomy", label: "分类与标签" },
  { id: "bindings", label: "资料绑定" },
  { id: "practice", label: "课程与小节练习" },
  { id: "review", label: "审核与发布" },
];

function DraftHeader({
  draft,
  currentRevision,
  onBack,
}: {
  draft: CourseDraftView;
  currentRevision: number;
  onBack?: () => void;
}) {
  return (
    <div className="panel-heading">
      <div>
        <div className="back-heading">
          {onBack ? (
            <button
              type="button"
              className="back-link"
              onClick={onBack}
              aria-label="返回课程列表"
              title="返回课程列表"
            >
              <NavigationIcon name="back" />
            </button>
          ) : null}
          <h2>{draft.name}</h2>
        </div>
        <p className="muted">
          维护人：{formatMaintainers(draft.maintainers)}{" "}
          <span className="draft-status">
            · {draft.published ? "已上线" : draft.previouslyPublished ? "已下线" : "尚未上线"}
            {" · 草稿版本 "}
            {currentRevision}
          </span>
        </p>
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
  resetToken,
  onSaved,
  onRefresh,
  onMetadataDirtyChange,
  onStructureDirtyChange,
  onTaxonomyDirtyChange,
  onPracticeDirtyChange,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number | null;
  currentRevision: number;
  tab: DraftTab;
  resetToken: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
  onMetadataDirtyChange: (dirty: boolean) => void;
  onStructureDirtyChange: (dirty: boolean) => void;
  onPracticeDirtyChange: (dirty: boolean) => void;
  onTaxonomyDirtyChange: (dirty: boolean) => void;
}) {
  return (
    <>
      <div role="tabpanel" hidden={tab !== "metadata"}>
        {tab === "metadata" || revision !== null ? (
          <MetadataEditor
            key={`metadata-${resetToken}`}
            courseId={courseId}
            draft={draft}
            revision={currentRevision}
            onSaved={onSaved}
            onRefresh={onRefresh}
            onDirtyChange={onMetadataDirtyChange}
          />
        ) : null}
      </div>
      <div role="tabpanel" hidden={tab !== "structure"}>
        <StructureEditor
          key={`structure-${resetToken}`}
          courseId={courseId}
          draft={draft}
          revision={currentRevision}
          onSaved={onSaved}
          onRefresh={onRefresh}
          onDirtyChange={onStructureDirtyChange}
        />
      </div>
      <div role="tabpanel" hidden={tab !== "taxonomy"}>
        <TaxonomyEditor
          key={`taxonomy-${resetToken}`}
          courseId={courseId}
          revision={currentRevision}
          active={tab === "taxonomy"}
          onSaved={onSaved}
          onRefresh={onRefresh}
          onDirtyChange={onTaxonomyDirtyChange}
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
      {tab === "practice" && (
        <div role="tabpanel">
          <PracticeEditor
            key={resetToken}
            draft={draft}
            revision={currentRevision}
            onSaved={onSaved}
            onRefresh={onRefresh}
            onDirtyChange={onPracticeDirtyChange}
          />
        </div>
      )}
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
  const [dirtyTabs, setDirtyTabs] = useState({
    metadata: false,
    structure: false,
    taxonomy: false,
    practice: false,
  });
  const [resetToken, setResetToken] = useState(0);
  const reportDirty = useCallback((tab: keyof typeof dirtyTabs, dirty: boolean) => {
    setDirtyTabs((current) => (current[tab] === dirty ? current : { ...current, [tab]: dirty }));
  }, []);
  const onMetadataDirtyChange = useCallback(
    (dirty: boolean) => reportDirty("metadata", dirty),
    [reportDirty],
  );
  const onStructureDirtyChange = useCallback(
    (dirty: boolean) => reportDirty("structure", dirty),
    [reportDirty],
  );
  const onTaxonomyDirtyChange = useCallback(
    (dirty: boolean) => reportDirty("taxonomy", dirty),
    [reportDirty],
  );
  const onPracticeDirtyChange = useCallback(
    (dirty: boolean) => reportDirty("practice", dirty),
    [reportDirty],
  );
  const anyDirty =
    dirtyTabs.practice || dirtyTabs.metadata || dirtyTabs.structure || dirtyTabs.taxonomy;
  const blocker = useUnsavedSectionGuard(anyDirty);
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
      <DraftHeader draft={draft} currentRevision={currentRevision} onBack={onBack} />
      <DraftTabs tab={tab} onTabChange={onTabChange} />
      <DraftPanels
        courseId={courseId}
        draft={draft}
        revision={revision}
        currentRevision={currentRevision}
        tab={tab}
        resetToken={resetToken}
        onSaved={saved}
        onRefresh={refreshDraft}
        onPracticeDirtyChange={onPracticeDirtyChange}
        onMetadataDirtyChange={onMetadataDirtyChange}
        onStructureDirtyChange={onStructureDirtyChange}
        onTaxonomyDirtyChange={onTaxonomyDirtyChange}
      />
      {blocker.status === "blocked" ? (
        <UnsavedChangesDialog
          description="离开页面后，未保存的课程信息、目录结构、练习或分类标签将丢失。"
          onCancel={blocker.reset}
          onConfirm={() => {
            setDirtyTabs({ metadata: false, structure: false, taxonomy: false, practice: false });
            setResetToken((current) => current + 1);
            blocker.proceed();
          }}
        />
      ) : null}
    </div>
  );
}
