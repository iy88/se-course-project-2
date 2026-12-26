import type { EmbeddedCourse } from "./SemanticNetworkPage";
import type { NetworkNode } from "./use-category-colors";
import { ReadingLink } from "../../components/reading/ReadingLink";
import type { SemanticEdge } from "./api";
import { DirectRelations } from "./DirectRelations";
import { edgeKey, edgeLabels, groupKey } from "./model";

export type Pick = (key: string) => void;

type DetailsProps = {
  node: NetworkNode;
  currentCourse?: EmbeddedCourse;
  coursesOnly: boolean;
  nodes: Map<string, NetworkNode>;
  edges: SemanticEdge[];
  expanded: boolean;
  expandable: boolean;
  busy: boolean;
  onPick: Pick;
  onExpand: () => void;
};

export function NodeDetails({
  node,
  currentCourse,
  coursesOnly,
  nodes,
  edges,
  expanded,
  expandable,
  busy,
  onPick,
  onExpand,
}: DetailsProps) {
  const related = edges
    .filter((edge) => edge.source === node.nodeKey || edge.target === node.nodeKey)
    .sort((left, right) => (right.similarity ?? -1) - (left.similarity ?? -1));

  return (
    <div className="semantic-node-details">
      <InspectorHeader node={node} />
      <div className="semantic-detail-actions">
        {currentCourse?.entrySectionId && (
          <ReadingLink
            className="button"
            courseId={node.courseId}
            sectionId={currentCourse.entrySectionId}
          >
            进入学习
          </ReadingLink>
        )}
        {!currentCourse && (
          <ReadingLink
            courseId={node.courseId}
            sectionId={node.sectionId ?? undefined}
            className="button"
          >
            {node.nodeType === "COURSE" ? "打开课程" : "打开正文"}
          </ReadingLink>
        )}
        {expandable ? (
          <button
            type="button"
            className="button button-secondary"
            disabled={busy}
            onClick={onExpand}
          >
            {node.nodeType === "COURSE"
              ? expanded
                ? "收起章节"
                : "展开章节"
              : expanded
                ? "收起关联"
                : "展开关联"}
          </button>
        ) : null}
      </div>
      {related.length > 0 && related.length < edges.length && (
        <DirectRelations
          key={node.nodeKey}
          node={node}
          nodes={nodes}
          related={related}
          onPick={onPick}
        />
      )}
      <div className="semantic-related-head">
        <h3>{coursesOnly ? "关联课程" : "相关课程与章节"}</h3>
        {related.some((edge) => edge.similarity != null) && <span>相似度</span>}
      </div>
      {related.length === 0 ? (
        <p className="muted">当前筛选下没有关联。</p>
      ) : (
        <ul className="semantic-related">
          {related.map((edge) => {
            const other = nodes.get(edge.source === node.nodeKey ? edge.target : edge.source);
            if (!other) return null;
            return (
              <li key={edgeKey(edge)}>
                <button type="button" onClick={() => onPick(other.nodeKey)}>
                  <i
                    className="semantic-swatch"
                    style={{ backgroundColor: other.fill, borderColor: other.stroke }}
                  />
                  <span>
                    <strong>{other.title}</strong>
                    {!coursesOnly && <small>{edgeLabels[edge.edgeType]}</small>}
                  </span>
                  {edge.similarity !== null && edge.similarity !== undefined ? (
                    <span className="semantic-score">{edge.similarity.toFixed(2)}</span>
                  ) : null}
                </button>
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}

function InspectorHeader({ node }: { node: NetworkNode }) {
  return (
    <header>
      <p>
        <i
          className="semantic-swatch"
          style={{ backgroundColor: node.fill, borderColor: node.stroke }}
        />
        {node.nodeType === "COURSE"
          ? `课程 · ${node.category?.name ?? "未分类"}`
          : `节 · ${[node.courseTitle, node.chapterTitle].filter(Boolean).join(" / ")}`}
      </p>
      <h2>{node.title}</h2>
    </header>
  );
}

function nodeGroups(nodes: NetworkNode[]) {
  const groups = new Map<string, { label: string; entries: NetworkNode[] }>();
  for (const node of nodes) {
    const key = node.nodeType === "COURSE" ? "courses" : groupKey(node);
    const found = groups.get(key);
    if (found) {
      found.entries.push(node);
    } else {
      groups.set(key, {
        label:
          node.nodeType === "COURSE"
            ? "课程"
            : [node.courseTitle, node.chapterTitle].filter(Boolean).join(" / "),
        entries: [node],
      });
    }
  }
  return [...groups.entries()];
}

export function NodeList({
  nodes,
  edges,
  coursesOnly,
  onPick,
}: {
  nodes: NetworkNode[];
  edges: SemanticEdge[];
  coursesOnly: boolean;
  onPick: Pick;
}) {
  const degree = new Map<string, number>();
  for (const { source, target } of edges) {
    for (const key of [source, target]) degree.set(key, (degree.get(key) ?? 0) + 1);
  }
  if (coursesOnly)
    nodes.sort((a, b) => (degree.get(b.nodeKey) ?? 0) - (degree.get(a.nodeKey) ?? 0));
  return (
    <div className="semantic-node-list">
      <div className="semantic-node-groups">
        {nodeGroups(nodes).map(([key, group]) => (
          <section key={key} aria-label={group.label}>
            {coursesOnly ? (
              <div className="semantic-list-head">
                <span>课程名称</span>
                <span>关联课程数</span>
              </div>
            ) : (
              <h3>{group.label}</h3>
            )}
            <ul>
              {group.entries.map((node) => (
                <li key={node.nodeKey}>
                  <button
                    type="button"
                    data-node={node.nodeKey}
                    onClick={() => onPick(node.nodeKey)}
                    title={[node.category?.name, node.title].filter(Boolean).join(" · ")}
                  >
                    <i
                      className="semantic-swatch"
                      style={{ backgroundColor: node.fill, borderColor: node.stroke }}
                    />
                    <span>{node.title}</span>
                    {coursesOnly && (
                      <small>
                        <span className="semantic-sr-only">关联课程 </span>
                        {degree.get(node.nodeKey) ?? 0} 门
                      </small>
                    )}
                  </button>
                </li>
              ))}
            </ul>
          </section>
        ))}
      </div>
    </div>
  );
}
