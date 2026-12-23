import type { NetworkNode } from "./use-category-colors";
import { useLayoutEffect, useRef } from "react";
import type { GraphScope, SemanticEdge } from "./api";
import { NodeDetails, NodeList, type Pick } from "./NetworkDetails";
import type { useExpansions } from "./use-expansions";

type Props = {
  scope: GraphScope;
  embedded: boolean;
  nodes: Map<string, NetworkNode>;
  edges: SemanticEdge[];
  selected?: NetworkNode;
  hasProjection: boolean;
  expansions: ReturnType<typeof useExpansions>;
  locate: Pick;
  onClose: () => void;
};

export function NetworkInspector({
  scope,
  embedded,
  nodes,
  edges,
  selected,
  hasProjection,
  expansions,
  locate,
  onClose,
}: Props) {
  const expanded = selected ? expansions.groups.has(selected.nodeKey) : false;
  const coursesOnly = [...nodes.values()].every((node) => node.nodeType === "COURSE");
  const selectedKey = selected?.nodeKey;
  const { panel, scroll, lastButton } = useInspectorPosition(selectedKey);
  return (
    <aside
      ref={panel}
      onScroll={(event) => {
        if (!selectedKey) scroll.current = event.currentTarget.scrollTop;
      }}
      className={`semantic-inspector${selected ? " semantic-inspector-open" : ""}`}
      aria-label="节点与详情"
    >
      {selected ? (
        <NodeDetails
          node={selected}
          coursesOnly={coursesOnly}
          currentCourse={
            embedded && selected.nodeType === "COURSE" && selected.courseId === scope.courseId
          }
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
          onClose={onClose}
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
        <NodeList
          nodes={[...nodes.values()]}
          edges={edges}
          coursesOnly={coursesOnly}
          onPick={(key) => {
            lastButton.current = key;
            scroll.current = panel.current?.scrollTop ?? 0;
            locate(key);
          }}
        />
      )}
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

function useInspectorPosition(selectedKey?: string) {
  const panel = useRef<HTMLElement>(null);
  const scroll = useRef(0);
  const lastButton = useRef<string | null>(null);
  useLayoutEffect(() => {
    const element = panel.current;
    if (!element) return;
    if (selectedKey) {
      element.scrollTop = 0;
      element.querySelector<HTMLButtonElement>(".semantic-close")?.focus({ preventScroll: true });
    } else {
      element.scrollTop = scroll.current;
      if (lastButton.current) {
        const button = [...element.querySelectorAll<HTMLButtonElement>("button")].find(
          (item) => item.dataset.node === lastButton.current,
        );
        button?.focus({ preventScroll: true });
        lastButton.current = null;
      }
    }
  }, [selectedKey]);
  return { panel, scroll, lastButton };
}
