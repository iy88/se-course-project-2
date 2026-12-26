import { practiceHref } from "../practice/navigation";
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

export function originHref(origin: QaOrigin | undefined | null): string | null {
  if (!origin?.courseId) return null;
  try {
    if (origin.type === "PRACTICE") return practiceHref(origin.courseId, origin.sectionId);
    if (origin.sectionId) {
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
      return `a:${message.messageId}:${message.status}:${message.thinking?.length ?? -1}:${message.content.length}`;
    })
    .join("|");
}
