import type { NetworkNode } from "./use-category-colors";
import { formatUpdateTime, type SemanticGraph } from "./api";

type Props = {
  nodes: NetworkNode[];
  availability: SemanticGraph["networkAvailability"];
  computedAt: string | null;
  edges: SemanticGraph["edges"];
  more: boolean;
  busy: boolean;
  onMore: () => void;
};

export function NetworkLegend({
  nodes,
  availability,
  computedAt,
  edges,
  more,
  busy,
  onMore,
}: Props) {
  const categories = new Map(
    nodes.flatMap((n) => (n.category ? [[n.category.categoryId, n] as const] : [])),
  );
  const types = new Set(edges.map((e) => e.edgeType));
  return (
    <footer className="semantic-legend">
      {categories.size > 0 && (
        <ul aria-label="课程分类">
          {[...categories].map(([id, n]) => (
            <li key={id}>
              <i
                className="semantic-swatch"
                style={{ backgroundColor: n.fill, borderColor: n.stroke }}
              />
              {n.category?.name}
            </li>
          ))}
        </ul>
      )}
      {types.size > 0 && (
        <ul aria-label="图例">
          {types.has("COURSE_SIMILARITY") && (
            <li>
              <i className="semantic-mark course-edge" />
              课程关联
            </li>
          )}
          {types.has("SECTION_LOCAL_SIMILARITY") && (
            <li>
              <i className="semantic-mark local" />
              同课关联
            </li>
          )}
          {types.has("SECTION_CROSS_SIMILARITY") && (
            <li>
              <i className="semantic-mark cross" />
              跨课关联
            </li>
          )}
          {types.has("COURSE_MEMBERSHIP") && (
            <li>
              <i className="semantic-mark membership" />
              结构归属
            </li>
          )}
        </ul>
      )}
      <div className="semantic-legend-foot">
        {computedAt || availability === "UPDATING" ? (
          <p role="status">
            {availability === "UPDATING" ? "后台更新中" : null}
            {computedAt ? (availability === "UPDATING" ? " · " : "更新于 ") : null}
            {computedAt ? <time dateTime={computedAt}>{formatUpdateTime(computedAt)}</time> : null}
          </p>
        ) : null}
        {more ? (
          <button
            type="button"
            className="button button-secondary"
            disabled={busy}
            onClick={onMore}
          >
            加载更多节点
          </button>
        ) : null}
      </div>
    </footer>
  );
}
