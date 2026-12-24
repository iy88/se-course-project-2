import type { CourseDraftView } from "./api";

export function formatMaintainers(maintainers: CourseDraftView["maintainers"]) {
  return (
    maintainers
      .map(({ displayName, email }) => (email ? `${displayName}（${email}）` : displayName))
      .join("、") || "暂无"
  );
}
