import { NavigationIcon } from "@project2/ui/shell";
import { Link, Outlet, useRouterState } from "@tanstack/react-router";
import { createContext, useCallback, useContext, useEffect, useRef, useState } from "react";
import { LoadingScreen, RetryPanel } from "../../components/StatusPanel";
import { parseTeacherCoursePath } from "../../identity";
import type { CourseDraftView } from "./api";
import { courseErrorMessage } from "./messages";
import { SectionBodyEditor } from "./SectionBodyEditor";
import { SectionTree } from "./SectionTree";
import { useCourseDraft } from "./useCourseDraft";

type SectionWorkspaceValue = {
  courseId: string;
  draft: CourseDraftView;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
};

const SectionWorkspaceContext = createContext<SectionWorkspaceValue | null>(null);

function useSectionWorkspace(): SectionWorkspaceValue {
  const value = useContext(SectionWorkspaceContext);
  if (!value) {
    throw new Error("Section workspace context is missing.");
  }
  return value;
}

function allSections(draft: CourseDraftView) {
  return draft.chapters.flatMap((chapter) =>
    chapter.sections.map((section) => ({ ...section, chapterTitle: chapter.title })),
  );
}

function SectionEmptyState() {
  const { courseId, draft } = useSectionWorkspace();
  const sections = allSections(draft);
  if (sections.length === 0) {
    return (
      <section className="panel section-editor-panel" aria-labelledby="draft-empty-section-heading">
        <h2 id="draft-empty-section-heading">小节正文</h2>
        <p className="muted">
          目录中还没有章节或小节。请先在课程设置的「目录结构」中添加章节和小节，再编辑正文。
        </p>
        <div className="actions">
          <Link
            className="navigation-icon-link button button-secondary button-sm"
            to="/teacher/courses/$courseId"
            params={{ courseId }}
            search={{ tab: "structure" }}
            aria-label="前往目录结构"
            title="前往目录结构"
          >
            <NavigationIcon name="forward" />
          </Link>
        </div>
      </section>
    );
  }
  const first = sections[0];
  return (
    <section className="panel section-editor-panel" aria-labelledby="draft-empty-section-heading">
      <h2 id="draft-empty-section-heading">小节正文</h2>
      <p className="muted">请选择要编辑的小节。</p>
      <div className="actions">
        <Link
          className="button button-secondary button-sm"
          to="/teacher/courses/$courseId/sections/$sectionId"
          params={{ courseId, sectionId: first.sectionId }}
        >
          打开第一节
        </Link>
      </div>
    </section>
  );
}

function MissingSection({ sectionId }: { sectionId: string }) {
  const { courseId, draft, onRefresh } = useSectionWorkspace();
  const sections = allSections(draft);
  const first = sections[0];
  return (
    <section className="panel section-editor-panel" aria-labelledby="missing-section-heading">
      <h2 id="missing-section-heading">小节不存在</h2>
      <p className="notice notice-error" role="alert">
        所选小节（{sectionId.slice(0, 8)}）不存在或已被移动、删除，请从目录中重新选择。
      </p>
      <div className="actions">
        <button
          type="button"
          className="button button-secondary button-sm"
          onClick={() => void onRefresh()}
        >
          刷新目录
        </button>
        {first ? (
          <Link
            className="button button-secondary button-sm"
            to="/teacher/courses/$courseId/sections/$sectionId"
            params={{ courseId, sectionId: first.sectionId }}
          >
            打开第一节
          </Link>
        ) : null}
        <Link
          className="navigation-icon-link button button-secondary button-sm"
          to="/teacher/courses/$courseId"
          params={{ courseId }}
          search={{ tab: "structure" }}
          aria-label="前往目录结构"
          title="前往目录结构"
        >
          <NavigationIcon name="forward" />
        </Link>
      </div>
    </section>
  );
}

export function SectionWorkspaceIndex() {
  return <SectionEmptyState />;
}

export function SectionWorkspaceSection({ sectionId }: { sectionId: string }) {
  const { courseId, draft, onSaved, onRefresh } = useSectionWorkspace();
  const section = allSections(draft).find((item) => item.sectionId === sectionId);
  if (!section) {
    return <MissingSection sectionId={sectionId} />;
  }
  return (
    <section className="panel section-editor-panel" aria-labelledby="draft-section-heading">
      <h2 id="draft-section-heading">{section.chapterTitle} / 小节正文</h2>
      <SectionBodyEditor
        key={section.sectionId}
        courseId={courseId}
        sectionId={section.sectionId}
        sectionTitle={section.title}
        draft={draft}
        onSaved={onSaved}
        onRefresh={onRefresh}
      />
    </section>
  );
}

export function SectionWorkspaceLayout({ courseId }: { courseId: string }) {
  const pathname = useRouterState({ select: (state) => state.location.pathname });
  const location = parseTeacherCoursePath(pathname);
  const selectedSectionId = location?.kind === "section" ? location.sectionId : undefined;
  const { draftQuery, revision, refreshDraft, saved } = useCourseDraft(courseId);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const toggleRef = useRef<HTMLButtonElement>(null);
  const closeDrawer = useCallback(() => {
    setDrawerOpen(false);
    toggleRef.current?.focus();
  }, []);

  useEffect(() => {
    setDrawerOpen(false);
  }, [selectedSectionId]);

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
  const contextValue: SectionWorkspaceValue = {
    courseId,
    draft,
    onSaved: saved,
    onRefresh: refreshDraft,
  };

  return (
    <SectionWorkspaceContext.Provider value={contextValue}>
      <section className="page">
        <header className="page-head">
          <div className="back-heading">
            <Link
              className="back-link"
              to="/teacher"
              aria-label="返回课程列表"
              title="返回课程列表"
            >
              <NavigationIcon name="back" />
            </Link>
            <h1>教师工作区</h1>
          </div>
          <p className="lead">
            {draft.name} · 草稿版本 {currentRevision}
          </p>
        </header>
        <div className="section-workspace-toolbar">
          <button
            ref={toggleRef}
            type="button"
            className="button button-secondary button-sm section-drawer-toggle"
            aria-expanded={drawerOpen}
            aria-controls="section-tree-drawer"
            onClick={() => setDrawerOpen(true)}
          >
            打开章节目录
          </button>
          <div className="actions">
            <Link
              className="button button-secondary button-sm"
              to="/teacher/courses/$courseId"
              params={{ courseId }}
            >
              课程设置
            </Link>
          </div>
        </div>
        <div className="section-workspace">
          <aside className="section-tree-panel section-tree-sidebar" aria-label="课程目录">
            <SectionTree
              courseId={courseId}
              chapters={draft.chapters}
              selectedSectionId={selectedSectionId}
            />
          </aside>
          <div className="section-editor-pane">
            <Outlet />
          </div>
          {drawerOpen ? (
            <SectionDrawer selectedSectionId={selectedSectionId} closeDrawer={closeDrawer} />
          ) : null}
        </div>
      </section>
    </SectionWorkspaceContext.Provider>
  );
}

function SectionDrawer({
  selectedSectionId,
  closeDrawer,
}: {
  selectedSectionId?: string;
  closeDrawer: () => void;
}) {
  const { courseId, draft } = useSectionWorkspace();
  const closeRef = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    closeRef.current?.focus();
    function handleKey(event: KeyboardEvent) {
      if (event.key === "Escape") closeDrawer();
    }
    document.addEventListener("keydown", handleKey);
    return () => document.removeEventListener("keydown", handleKey);
  }, [closeDrawer]);

  return (
    <>
      <div className="section-drawer-backdrop" onClick={closeDrawer} />
      <aside
        id="section-tree-drawer"
        className="section-tree-panel section-drawer"
        role="dialog"
        aria-modal="true"
        aria-label="章节目录"
      >
        <div className="panel-heading">
          <button ref={closeRef} type="button" className="link-button" onClick={closeDrawer}>
            关闭章节目录
          </button>
          <h2>章节目录</h2>
        </div>
        <SectionTree
          courseId={courseId}
          chapters={draft.chapters}
          selectedSectionId={selectedSectionId}
          onSelectSection={closeDrawer}
        />
      </aside>
    </>
  );
}
