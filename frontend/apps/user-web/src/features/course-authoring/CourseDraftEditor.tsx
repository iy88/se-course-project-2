import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { LoadingScreen, RetryPanel } from "../../components/StatusPanel";
import { courseAuthoringApi, type CourseDraftView } from "./api";
import { BindingsPanel } from "./BindingsPanel";
import { courseErrorMessage } from "./messages";
import { MetadataEditor } from "./MetadataEditor";
import { ReviewPanel } from "./ReviewPanel";
import { SectionEditor } from "./SectionEditor";
import { StructureEditor } from "./StructureEditor";
import { TaxonomyEditor } from "./TaxonomyEditor";

type DraftTab = "metadata" | "structure" | "content" | "taxonomy" | "bindings" | "review";

const tabs: { id: DraftTab; label: string }[] = [
  { id: "metadata", label: "课程信息" },
  { id: "structure", label: "目录结构" },
  { id: "content", label: "小节正文" },
  { id: "taxonomy", label: "分类与标签" },
  { id: "bindings", label: "资料绑定" },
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
        <h2>{draft.name}</h2>
        <p className="muted">
          维护人：{draft.maintainers.map((item) => item.displayName).join("、") || "暂无"}
          {" · "}
          {draft.published ? "已上线" : "尚未上线"}
          {" · 草稿版本 "}
          {currentRevision}
        </p>
      </div>
      {onBack ? (
        <button type="button" className="button button-secondary button-sm" onClick={onBack}>
          返回课程列表
        </button>
      ) : null}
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
      <div role="tabpanel" hidden={tab !== "content"}>
        <SectionEditor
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

export function CourseDraftEditor({ courseId, onBack }: { courseId: string; onBack?: () => void }) {
  const queryClient = useQueryClient();
  const draftQuery = useQuery({
    queryKey: ["protected", "course-authoring", "draft", courseId],
    queryFn: () => courseAuthoringApi.getDraft(courseId),
    retry: false,
  });
  const [tab, setTab] = useState<DraftTab>("metadata");
  const [revision, setRevision] = useState<number | null>(null);

  useEffect(() => {
    if (draftQuery.data) {
      setRevision(draftQuery.data.draftRevision);
    }
  }, [draftQuery.data]);

  async function refreshDraft() {
    const result = await draftQuery.refetch();
    if (result.data) {
      setRevision(result.data.draftRevision);
    }
  }

  function saved(nextRevision: number) {
    setRevision(nextRevision);
    void queryClient.invalidateQueries({ queryKey: ["protected", "course-authoring"] });
  }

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
      <DraftTabs tab={tab} onTabChange={setTab} />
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
