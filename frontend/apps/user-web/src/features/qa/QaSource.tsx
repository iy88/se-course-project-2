import { useQuery } from "@tanstack/react-query";
import { createContext, useContext, type ReactNode } from "react";
import { protectedQueryKey, type Identity } from "../../identity";
import { isPrefetchTooLarge, loadCourseDetail, readCourseSection } from "../../reading/api";
import type { QaCreateSessionRequest, QaOrigin, QaTitleSnapshots } from "./types";
import { originHref } from "./workspace-utils";

const scopes = {
  COURSE: {
    label: "课程问答",
    icon: "course",
    example: "例如，这门课有哪些核心概念？",
    fallback: "这门课程",
  },
  SECTION: {
    label: "小节问答",
    icon: "chapter",
    example: "例如，能用一个例子解释本节的重点吗？",
    fallback: "当前小节",
  },
  PRACTICE: {
    label: "练习问答",
    icon: "tasks",
    example: "例如，可以给我一点解题提示吗？",
    fallback: "当前练习",
  },
  MATERIAL: {
    label: "资料问答",
    icon: "material",
    example: "例如，这份资料中有哪些关键结论？",
    fallback: "当前资料",
  },
} as const;

type Source = (typeof scopes)[keyof typeof scopes] & {
  title: string;
  detail: string[];
  href: string | null;
  backLabel: string;
};

const QaSourceContext = createContext<{
  source: Source | null;
  scope?: string;
}>({ source: null });

export function useQaSource() {
  return useContext(QaSourceContext).source;
}

export function useQaScope() {
  return useContext(QaSourceContext).scope;
}

// Resolve display names only. The server validates the origin on the first send or upload.
async function readTitles(
  entry: Exclude<QaCreateSessionRequest, { origin: "DIRECT" }>,
  signal: AbortSignal,
): Promise<QaTitleSnapshots> {
  if (!entry.courseId) return {};
  const course = await loadCourseDetail(
    entry.courseId,
    signal,
    entry.origin === "MATERIAL" && !entry.sectionId
      ? {
          materialScope: "ALL",
          materialVersionId: entry.materialVersionId,
        }
      : undefined,
  );
  const courseTitle = course.name;
  if (entry.origin === "COURSE") return { courseTitle };
  const sectionId = entry.sectionId;
  if (!sectionId) {
    const match =
      entry.origin === "MATERIAL"
        ? course.materials.find((item) => item.materialVersionId === entry.materialVersionId)
        : undefined;
    return { courseTitle, materialTitle: match?.materialName };
  }
  const section = course.chapters
    .flatMap((chapter) => chapter.sections)
    .find((item) => item.sectionId === sectionId);
  if (!section) return { courseTitle };
  if (entry.origin === "SECTION" || entry.origin === "PRACTICE")
    return { courseTitle, sectionTitle: section.title };

  // A material ID from the catalogue is not a material version ID.
  const body = await readCourseSection(entry.courseId, sectionId, {
    signal,
    contentId: course.contentId,
  });
  if (isPrefetchTooLarge(body)) return { courseTitle };
  const match = body.references.find((ref) => ref.materialVersionId === entry.materialVersionId);
  if (!match) return { courseTitle };
  return { courseTitle, sectionTitle: section.title, materialTitle: match.materialName };
}

function practiceSource(origin: QaOrigin): Source {
  const { courseTitle, sectionTitle } = origin.titleSnapshots ?? {};
  const subject = origin.questionIndex == null ? "整份练习" : `第 ${origin.questionIndex + 1} 题`;
  return {
    ...scopes.PRACTICE,
    title: `${sectionTitle || courseTitle || "练习"} · ${subject}`,
    detail: sectionTitle && courseTitle ? [courseTitle] : [],
    href: originHref(origin),
    backLabel: "返回练习",
  };
}

function describeSource(origin: QaOrigin, pending: boolean): Source | null {
  if (origin.type === "DIRECT") return null;
  const scope = scopes[origin.type];
  const { courseTitle, sectionTitle, materialTitle } = origin.titleSnapshots ?? {};
  if (origin.type === "PRACTICE") return practiceSource(origin);
  const title =
    origin.type === "COURSE"
      ? courseTitle
      : origin.type === "SECTION"
        ? sectionTitle
        : materialTitle;
  const detail: string[] = [];
  if (pending) detail.push("正在读取来源…");
  else if (!title) {
    if (courseTitle) detail.push(courseTitle);
    detail.push("暂时无法显示来源名称。");
  } else if (origin.type === "COURSE")
    detail.push("结合课程资料和章节正文查找答案，点击资料引用可回看原文。");
  else {
    if (courseTitle) detail.push(courseTitle);
    if (origin.type === "MATERIAL" && sectionTitle) detail.push(sectionTitle);
  }
  return {
    ...scope,
    title: title || scope.fallback,
    detail,
    href: originHref(origin),
    backLabel: origin.sectionId ? "返回小节" : "返回课程",
  };
}

function scopeLabel(type: QaOrigin["type"], courseId?: string | null, sectionId?: string | null) {
  if (type === "DIRECT") return "全部可用课程资料";
  if (type === "PRACTICE")
    return sectionId ? "题目、课程信息与本小节正文及资料" : "题目、本课程全部资料与章节正文";
  if (type === "SECTION") return "本小节正文与资料";
  if (type === "MATERIAL") {
    if (sectionId) return "当前资料与来源小节正文";
    if (!courseId) return "仅当前资料";
  }
  return "本课程全部资料与章节正文";
}

function previewSource(
  preview: Exclude<QaCreateSessionRequest, { origin: "DIRECT" }> | undefined,
  titles: QaTitleSnapshots | null | undefined,
): QaOrigin | undefined {
  return (
    preview && {
      type: preview.origin,
      courseId: preview.courseId,
      sectionId:
        preview.origin === "COURSE" || (preview.origin === "MATERIAL" && !titles?.sectionTitle)
          ? undefined
          : preview.sectionId,
      ...(preview.origin === "PRACTICE"
        ? { practiceVersionId: preview.practiceVersionId, questionIndex: preview.questionIndex }
        : {}),
      titleSnapshots: titles,
    }
  );
}

export function QaSourceProvider({
  identity,
  entry,
  origin,
  children,
}: {
  identity: Identity;
  entry?: QaCreateSessionRequest;
  origin?: QaOrigin;
  children: ReactNode;
}) {
  const preview = entry && entry.origin !== "DIRECT" ? entry : undefined;
  const titles = useQuery({
    queryKey: protectedQueryKey(identity, "qa", "entry", preview),
    enabled: !origin && Boolean(preview?.courseId),
    queryFn: ({ signal }) => (preview ? readTitles(preview, signal) : null),
    retry: false,
    staleTime: 30_000,
  });

  const current = origin ?? previewSource(preview, titles.data);
  const source = current ? describeSource(current, !origin && titles.isLoading) : null;
  const scope = origin
    ? scopeLabel(origin.type, origin.courseId, origin.sectionId)
    : entry &&
      scopeLabel(
        entry.origin,
        preview?.courseId,
        preview && "sectionId" in preview ? preview.sectionId : undefined,
      );
  return <QaSourceContext.Provider value={{ source, scope }}>{children}</QaSourceContext.Provider>;
}
