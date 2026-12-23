import { ReadingLink } from "../../components/reading/ReadingLink";
import type { SemanticEdge, SemanticNode } from "./api";
import { edgeKey, edgeLabels, groupKey } from "./model";

export type Pick = (key: string) => void;

type DetailsProps = {
  node: SemanticNode;
  nodes: Map<string, SemanticNode>;
  edges: SemanticEdge[];
  expanded: boolean;
  expandable: boolean;
  busy: boolean;
  onPick: Pick;
  onExpand: () => void;
  onClose: () => void;
};

export function NodeDetails({
  node,
  nodes,
  edges,
  expanded,
  expandable,
  busy,
  onPick,
  onExpand,
  onClose,
}: DetailsProps) {
  const related = edges
    .filter((edge) => edge.source === node.nodeKey || edge.target === node.nodeKey)
    .sort((left, right) => (right.similarity ?? -1) - (left.similarity ?? -1));

  return (
    <div className="semantic-node-details">
      <header>
        <div>
          <p>
            {node.nodeType === "COURSE"
              ? "课程"
              : [node.courseTitle, node.chapterTitle].filter(Boolean).join(" / ")}
          </p>
          <h2>{node.title}</h2>
        </div>
        <button
          type="button"
          className="semantic-close"
          aria-label="关闭节点详情"
          onClick={onClose}
        >
          ×
        </button>
      </header>
      <div className="semantic-detail-actions">
        <ReadingLink
          courseId={node.courseId}
          sectionId={node.sectionId ?? undefined}
          className="button"
        >
          {node.nodeType === "COURSE" ? "打开课程" : "打开正文"}
        </ReadingLink>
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
      <h3>相关课程与章节</h3>
      {related.length === 0 ? (
        <p className="muted">当前筛选下没有关联。</p>
      ) : (
        <>
          <p className="semantic-score-label">关联强度以系数表示</p>
          <ul className="semantic-related">
            {related.map((edge) => {
              const other = nodes.get(edge.source === node.nodeKey ? edge.target : edge.source);
              if (!other) return null;
              return (
                <li key={edgeKey(edge)}>
                  <button type="button" onClick={() => onPick(other.nodeKey)}>
                    <span>
                      <strong>{other.title}</strong>
                      <small>{edgeLabels[edge.edgeType]}</small>
                    </span>
                    {edge.similarity !== null && edge.similarity !== undefined ? (
                      <span className="semantic-score">{edge.similarity.toFixed(2)}</span>
                    ) : null}
                  </button>
                </li>
              );
            })}
          </ul>
        </>
      )}
    </div>
  );
}

function nodeGroups(nodes: SemanticNode[]) {
  const groups = new Map<string, { label: string; entries: SemanticNode[] }>();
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
  selected,
  onPick,
}: {
  nodes: SemanticNode[];
  selected: string | null;
  onPick: Pick;
}) {
  return (
    <details className="semantic-node-list">
      <summary>
        节点列表 <span>{nodes.length}</span>
      </summary>
      <div className="semantic-node-groups">
        {nodeGroups(nodes).map(([key, group]) => (
          <section key={key} aria-label={group.label}>
            <h3>{group.label}</h3>
            <ul>
              {group.entries.map((node) => (
                <li key={node.nodeKey}>
                  <button
                    type="button"
                    aria-pressed={selected === node.nodeKey}
                    onClick={() => onPick(node.nodeKey)}
                    title={node.title}
                  >
                    <i
                      className={
                        node.nodeType === "COURSE"
                          ? "semantic-mark course"
                          : "semantic-mark section"
                      }
                      aria-hidden="true"
                    />
                    <span>{node.title}</span>
                  </button>
                </li>
              ))}
            </ul>
          </section>
        ))}
      </div>
    </details>
  );
}
