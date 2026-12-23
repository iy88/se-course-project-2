import type { EmbeddedCourse } from "./SemanticNetworkPage";
import type { NetworkNode } from "./use-category-colors";
import { useLayoutEffect, useRef } from "react";
import type { GraphScope, SemanticEdge } from "./api";
import { NodeDetails, NodeList, type Pick } from "./NetworkDetails";
import type { useExpansions } from "./use-expansions";

type Props = {
  scope: GraphScope;
  embedded?: EmbeddedCourse;
  nodes: Map<string, NetworkNode>;
  edges: SemanticEdge[];
  selected?: NetworkNode;
  hasProjection: boolean;
  expansions: ReturnType<typeof useExpansions>;
  locate: Pick;
  onBack?: () => void;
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
  onBack,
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
      className="semantic-inspector"
      aria-label="节点与详情"
    >
      <InspectorBar
        count={nodes.size}
        coursesOnly={coursesOnly}
        selected={Boolean(selected)}
        onBack={onBack}
        onClose={onClose}
      />
      {selected ? (
        <NodeDetails
          node={selected}
          coursesOnly={coursesOnly}
          currentCourse={
            selected.nodeType === "COURSE" && selected.courseId === scope.courseId
              ? embedded
              : undefined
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
    if (selectedKey || !lastButton.current) {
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

function InspectorBar({
  count,
  coursesOnly,
  selected,
  onBack,
  onClose,
}: {
  count: number;
  coursesOnly: boolean;
  selected: boolean;
  onBack?: () => void;
  onClose: () => void;
}) {
  return (
    <div className="semantic-inspector-bar">
      {selected && onBack ? (
        <button type="button" className="semantic-back" onClick={onBack}>
          <svg
            width="16"
            height="16"
            viewBox="0 0 24 24"
            aria-hidden="true"
            fill="none"
            stroke="currentColor"
            strokeWidth="2"
          >
            <path d="M15 5l-7 7 7 7" />
          </svg>
          {coursesOnly ? "返回课程列表" : "返回节点列表"}
        </button>
      ) : selected ? (
        <span>节点详情</span>
      ) : (
        <h2>{coursesOnly ? `课程列表（${count} 门）` : `节点列表（${count} 个）`}</h2>
      )}
      <button type="button" className="semantic-close" aria-label="关闭面板" onClick={onClose}>
        <svg
          width="18"
          height="18"
          viewBox="0 0 24 24"
          aria-hidden="true"
          stroke="currentColor"
          strokeWidth="2"
          strokeLinecap="round"
        >
          <path d="M6 6l12 12M18 6L6 18" />
        </svg>
      </button>
    </div>
  );
}
