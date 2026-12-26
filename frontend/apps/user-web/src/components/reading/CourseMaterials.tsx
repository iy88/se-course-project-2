import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { QaEntryButton } from "../../features/qa/QaEntryLink";
import { coursePageSize, loadCourseDetail, type CourseDetail } from "../../reading/api";
import { CourseMaterialLink } from "./CourseMaterialLink";

function typeLabel(type: string) {
  const formats: Record<string, string> = {
    "application/vnd.openxmlformats-officedocument.presentationml.presentation": "PPTX",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document": "DOCX",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet": "XLSX",
    "application/vnd.ms-powerpoint": "PPT",
    "text/plain": "TXT",
    "text/markdown": "Markdown",
  };
  return formats[type] ?? (type.split("/").pop() || type).toUpperCase();
}

export function CourseMaterials({ first }: { first: CourseDetail }) {
  const [scope, setScope] = useState<"PUBLIC" | "ALL">("PUBLIC");
  const [page, setPage] = useState(1);
  const [mediaType, setMediaType] = useState("");
  const { courseId, contentId } = first;
  const initial = scope === "PUBLIC" && !mediaType && page === 1;
  const query = useQuery({
    queryKey: ["reading", "materials", courseId, contentId, scope, mediaType, page],
    queryFn: ({ signal }) =>
      loadCourseDetail(courseId, signal, {
        page,
        mediaType: mediaType || undefined,
        materialScope: scope,
      }),
    enabled: !initial,
    retry: false,
  });
  const data = initial ? first : query.data;
  const types = data?.materialTypes ?? [];
  const pages = Math.ceil((data?.materialTotal ?? 0) / coursePageSize);
  const current = data?.contentId === contentId;
  return (
    <section className="course-materials" aria-label="课程资料">
      <header>
        <div role="group" aria-label="资料范围">
          {(["PUBLIC", "ALL"] as const).map((value) => (
            <button
              key={value}
              type="button"
              aria-pressed={scope === value}
              onClick={() => {
                if (scope !== value) {
                  setScope(value);
                  setMediaType("");
                  setPage(1);
                }
              }}
            >
              {value === "PUBLIC" ? "课程公共" : "课程全部"}
            </button>
          ))}
        </div>

        {types.length > 1 || mediaType ? (
          <select
            aria-label="资料类型"
            value={mediaType}
            onChange={(event) => {
              setPage(1);
              setMediaType(event.target.value);
            }}
          >
            <option value="">全部类型</option>
            {types.map((type) => (
              <option key={type} value={type}>
                {typeLabel(type)}
              </option>
            ))}
          </select>
        ) : null}
      </header>
      {current && data ? (
        data.materials.length ? (
          <ul>
            {data.materials.map((item) => (
              <li key={item.materialId}>
                {item.mediaType ? <span>{typeLabel(item.mediaType)}</span> : null}
                <CourseMaterialLink
                  courseId={courseId}
                  materialId={item.materialId}
                  versionId={item.materialVersionId}
                >
                  {item.materialName}
                </CourseMaterialLink>
                {item.materialVersionId ? (
                  <QaEntryButton courseId={courseId} materialVersionId={item.materialVersionId} />
                ) : null}
              </li>
            ))}
          </ul>
        ) : (
          <p className="muted" role="status">
            {mediaType || page > 1
              ? "暂无符合条件的资料"
              : scope === "PUBLIC"
                ? "暂无课程公共资料"
                : "暂无课程资料"}
          </p>
        )
      ) : data ? (
        <p role="alert">课程内容已更新，请刷新页面。</p>
      ) : query.isError ? (
        <p role="alert">
          课程资料加载失败。
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </p>
      ) : (
        <p role="status">正在读取资料…</p>
      )}
      {current && (pages > 1 || page > 1) ? (
        <footer>
          <button
            className="link-button"
            type="button"
            disabled={page === 1}
            onClick={() => setPage(page - 1)}
          >
            上一页
          </button>
          <span>
            第 {page} 页，共 {pages} 页
          </span>
          <button
            className="link-button"
            type="button"
            disabled={page >= pages}
            onClick={() => setPage(page + 1)}
          >
            下一页
          </button>
        </footer>
      ) : null}
    </section>
  );
}
