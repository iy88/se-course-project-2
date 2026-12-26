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
  originType?: QaOrigin["type"];
}>({ source: null });

export function useQaSource() {
  return useContext(QaSourceContext).source;
}

export function useQaOriginType() {
  return useContext(QaSourceContext).originType;
}

// Resolve display names only. The server validates the origin on the first send or upload.
async function readTitles(
  entry: Exclude<QaCreateSessionRequest, { origin: "DIRECT" }>,
  sourceSectionId: string | undefined,
  signal: AbortSignal,
): Promise<QaTitleSnapshots> {
  if (!entry.courseId) return {};
  const course = await loadCourseDetail(entry.courseId, signal);
  const courseTitle = course.name;
  if (entry.origin === "COURSE") return { courseTitle };
  const sectionId = entry.origin === "SECTION" ? entry.sectionId : sourceSectionId;
  if (!sectionId) return { courseTitle };
  const section = course.chapters
    .flatMap((chapter) => chapter.sections)
    .find((item) => item.sectionId === sectionId);
  if (!section) return { courseTitle };
  if (entry.origin === "SECTION") return { courseTitle, sectionTitle: section.title };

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

function describeSource(origin: QaOrigin, pending: boolean): Source | null {
  if (origin.type === "DIRECT") return null;
  const scope = scopes[origin.type];
  const { courseTitle, sectionTitle, materialTitle } = origin.titleSnapshots ?? {};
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
    detail.push("在这门课的资料中查找答案，点击引用可回看原文。");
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

function materialSectionHint(
  preview: QaCreateSessionRequest | undefined,
  origin: QaOrigin | undefined,
  titles: QaTitleSnapshots | null | undefined,
  sourceSectionId?: string,
) {
  // Section IDs are navigation hints only for materials. Never add them to QA-01.
  if (preview?.origin !== "MATERIAL" || !titles?.sectionTitle) return undefined;
  if (!origin) return sourceSectionId;
  return origin.type === "MATERIAL" &&
    origin.courseId === preview.courseId &&
    origin.materialVersionId === preview.materialVersionId
    ? sourceSectionId
    : undefined;
}

export function QaSourceProvider({
  identity,
  entry,
  sourceSectionId,
  origin,
  children,
}: {
  identity: Identity;
  entry?: QaCreateSessionRequest;
  sourceSectionId?: string;
  origin?: QaOrigin;
  children: ReactNode;
}) {
  const preview = entry && entry.origin !== "DIRECT" ? entry : undefined;
  const titles = useQuery({
    queryKey: protectedQueryKey(identity, "qa", "entry", preview, sourceSectionId),
    enabled: !origin && Boolean(preview?.courseId),
    queryFn: ({ signal }) => (preview ? readTitles(preview, sourceSectionId, signal) : null),
    retry: false,
    staleTime: 30_000,
  });

  const materialSection = materialSectionHint(preview, origin, titles.data, sourceSectionId);
  const current = origin
    ? { ...origin, sectionId: origin.sectionId ?? materialSection }
    : preview && {
        type: preview.origin,
        courseId: preview.courseId,
        sectionId: preview.origin === "SECTION" ? preview.sectionId : materialSection,
        titleSnapshots: titles.data,
      };
  const source = current ? describeSource(current, !origin && titles.isLoading) : null;
  const originType = origin?.type ?? entry?.origin;
  return (
    <QaSourceContext.Provider value={{ source, originType }}>{children}</QaSourceContext.Provider>
  );
}
