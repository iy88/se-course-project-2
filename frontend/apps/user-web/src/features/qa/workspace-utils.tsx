import { courseHref } from "@project2/api-client";
import { useEffect, useState } from "react";
import type { QaOrigin, QaSessionSnapshot } from "./types";

export function useMediaQuery(query: string): boolean {
  const [matches, setMatches] = useState(() =>
    typeof window === "undefined" ? false : window.matchMedia(query).matches,
  );
  useEffect(() => {
    const list = window.matchMedia(query);
    const update = () => setMatches(list.matches);
    update();
    list.addEventListener("change", update);
    return () => list.removeEventListener("change", update);
  }, [query]);
  return matches;
}

export function originTitle(origin: QaOrigin | undefined | null): string {
  if (!origin) return "问答";
  if (origin.type === "COURSE") return origin.titleSnapshots?.courseTitle || "课程问答";
  if (origin.type === "SECTION") {
    return origin.titleSnapshots?.sectionTitle || origin.titleSnapshots?.courseTitle || "章节问答";
  }
  if (origin.type === "MATERIAL") return origin.titleSnapshots?.materialTitle || "资料问答";
  return "问答";
}

export function originDetail(origin: QaOrigin | undefined | null): string {
  if (!origin) return "";
  const snapshots = origin.titleSnapshots;
  if (origin.type === "COURSE") return "课程问答";
  if (origin.type === "SECTION") {
    return snapshots?.courseTitle ? `来源：${snapshots.courseTitle}` : "章节问答";
  }
  if (origin.type === "MATERIAL") {
    return [snapshots?.courseTitle ? `来源：${snapshots.courseTitle}` : "", "资料问答"]
      .filter(Boolean)
      .join(" · ");
  }
  return "直接提问，不限定课程";
}

export function originHref(origin: QaOrigin | undefined | null): string | null {
  if (!origin?.courseId) return null;
  try {
    if (origin.type === "SECTION" && origin.sectionId) {
      return courseHref(origin.courseId, origin.sectionId);
    }
    return courseHref(origin.courseId);
  } catch {
    return null;
  }
}

export function mergeMessagesSignature(snapshot: QaSessionSnapshot | null): string {
  if (!snapshot) return "";
  return snapshot.messages
    .map((message) => {
      if (message.role === "USER") return `u:${message.messageId}:${message.text.length}`;
      return `a:${message.messageId}:${message.status}:${message.parts
        .map((part) => `${part.partId}:${part.markdown.length}`)
        .join(",")}`;
    })
    .join("|");
}

export function ArchiveReason({ reason }: { reason: string | null }) {
  if (!reason) return null;
  if (reason === "SOURCE_EXPIRED") return <>引用的资料版本已更新或撤下</>;
  if (reason === "ATTACHMENT_EXPIRED") return <>会话附件已过期</>;
  if (reason === "DEPENDENCY_INVALID") return <>历史依赖已失效</>;
  return <>{reason}</>;
}
