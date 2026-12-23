import { useLayoutEffect, useRef } from "react";
import type { GraphScope, SemanticEdge, SemanticNode } from "./api";
import { NodeDetails, NodeList, type Pick } from "./NetworkDetails";
import type { useExpansions } from "./use-expansions";

type Props = {
  scope: GraphScope;
  nodes: Map<string, SemanticNode>;
  edges: SemanticEdge[];
  selected?: SemanticNode;
  showDetails: boolean;
  hasProjection: boolean;
  expansions: ReturnType<typeof useExpansions>;
  locate: Pick;
  onClose: () => void;
};

export function NetworkInspector({
  scope,
  nodes,
  edges,
  selected,
  showDetails,
  hasProjection,
  expansions,
  locate,
  onClose,
}: Props) {
  const expanded = selected ? expansions.groups.has(selected.nodeKey) : false;
  const panel = useRef<HTMLElement>(null);
  const selectedKey = selected?.nodeKey;
  useLayoutEffect(() => {
    if (!selectedKey) return;
    panel.current?.scrollTo(0, 0);
    if (showDetails && window.matchMedia("(max-width: 760px)").matches) {
      panel.current
        ?.querySelector<HTMLButtonElement>(".semantic-close")
        ?.focus({ preventScroll: true });
    }
  }, [selectedKey, showDetails]);
  return (
    <aside
      ref={panel}
      className={`semantic-inspector${showDetails && selected ? " semantic-inspector-open" : ""}`}
      aria-label="节点与详情"
    >
      {selected ? (
        <NodeDetails
          node={selected}
          nodes={nodes}
          edges={edges}
          expanded={expanded}
          expandable={
            hasProjection &&
            (selected.nodeType === "SECTION" ||
              selected.courseId !== scope.courseId ||
              Boolean(scope.sectionId))
          }
          busy={expansions.busy}
          onPick={locate}
          onClose={() => {
            onClose();
            panel.current?.querySelector<HTMLElement>("summary")?.focus({ preventScroll: true });
          }}
          onExpand={() => {
            if (expanded) expansions.collapse(selected.nodeKey);
            else
              void expansions.load(selected.nodeKey, {
                courseId: selected.courseId,
                sectionId: selected.sectionId ?? undefined,
                includeCrossCourse: true,
              });
          }}
        />
      ) : (
        <div className="semantic-inspector-intro">
          <h2>节点详情</h2>
          <p>选择课程或章节，查看关联并打开正文。</p>
        </div>
      )}
      <NodeList nodes={[...nodes.values()]} selected={selected?.nodeKey ?? null} onPick={locate} />
      {selected && expansions.groups.get(selected.nodeKey)?.pages.at(-1)?.nextCursor ? (
        <button
          type="button"
          className="button button-secondary semantic-more"
          disabled={expansions.busy}
          onClick={() => {
            const group = expansions.groups.get(selected.nodeKey);
            if (group) void expansions.load(selected.nodeKey, group.scope, true);
          }}
        >
          更多关联
        </button>
      ) : null}
    </aside>
  );
}
