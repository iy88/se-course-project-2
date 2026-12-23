import { NetworkBoundary } from "./NetworkBoundary";
import type { EmbeddedCourse } from "./SemanticNetworkPage";
import { useMemo, useRef, useState } from "react";
import type { Identity } from "../../identity";
import type { GraphScope, SemanticGraph } from "./api";
import type { Filters } from "./model";
import { NetworkControls } from "./NetworkControls";
import { NetworkInspector } from "./NetworkInspector";
import { NetworkLegend } from "./NetworkLegend";
import { NetworkStage } from "./NetworkStage";
import { useExpansions } from "./use-expansions";
import { useNetworkSelection } from "./use-network-selection";

type Props = {
  root: SemanticGraph;
  embedded?: EmbeddedCourse;
  scope: GraphScope;
  identity: Identity;
  refresh: (changed: boolean) => void;
};

export function NetworkWorkspace({ root, scope, identity, refresh, embedded }: Props) {
  const [filters, setFilters] = useState<Filters>({
    local: true,
    cross: true,
    strength: root.minimumSimilarity,
    isolated: false,
  });
  const [listOpen, setListOpen] = useState(false);
  const listButton = useRef<HTMLButtonElement>(null);
  const expansions = useExpansions(identity, root, refresh);
  const selection = useNetworkSelection(root, scope, filters, expansions.groups, Boolean(embedded));
  function dismiss() {
    if (!selection.selected && !listOpen) return;
    selection.close();
    setListOpen(false);
    listButton.current?.focus({ preventScroll: true });
  }
  const pageGroup = expansions.groups.get("root");
  const more = pageGroup ? pageGroup.pages.at(-1)?.nextCursor : root.nextCursor;
  const { nodes, connected, canvasNodes, associations } = useCanvasNodes(selection, filters);
  return (
    <div
      className="semantic-workspace"
      onKeyDown={(event) => {
        if (event.key === "Escape" && (selection.selected || listOpen)) dismiss();
      }}
    >
      {nodes.length > 0 && (
        <NetworkControls
          identity={identity}
          nodes={nodes}
          count={associations}
          isolated={nodes.length - connected.size}
          filters={filters}
          minimum={root.minimumSimilarity}
          listButton={listButton}
          listOpen={listOpen && !selection.selected}
          onList={() => {
            setListOpen(Boolean(selection.selected) || !listOpen);
            selection.close();
          }}
          onFilter={setFilters}
          onResult={embedded ? undefined : selection.searchPick}
        />
      )}
      {expansions.notice ? (
        <p className="semantic-notice" role="status">
          {expansions.notice.message}{" "}
          {expansions.notice.retry ? (
            <button type="button" onClick={expansions.notice.retry}>
              重试展开
            </button>
          ) : null}
        </p>
      ) : null}
      <div className="semantic-split">
        <NetworkBoundary label="网络画布" className="semantic-stage semantic-stage-state">
          <NetworkStage
            courseId={scope.courseId}
            availability={root.networkAvailability}
            nodes={canvasNodes}
            filtered={nodes.length > 0}
            embedded={Boolean(embedded)}
            edges={selection.edges}
            selection={selection.selected?.nodeKey ?? null}
            focusNode={selection.focusNode}
            dismiss={dismiss}
            pick={selection.pick}
            open={selection.open}
          />
        </NetworkBoundary>
        {nodes.length && (selection.selected || listOpen) ? (
          <NetworkInspector
            scope={scope}
            embedded={embedded}
            nodes={selection.nodes}
            edges={selection.edges}
            selected={selection.selected}
            hasProjection={Boolean(root.projectionId)}
            expansions={expansions}
            locate={selection.locate}
            onClose={dismiss}
            onBack={listOpen ? selection.close : undefined}
          />
        ) : null}
      </div>
      <NetworkLegend
        nodes={canvasNodes}
        availability={root.networkAvailability}
        edges={selection.edges}
        computedAt={root.computedAt}
        busy={expansions.busy}
        more={Boolean(more)}
        onMore={() => void expansions.load("root", scope, true)}
      />
    </div>
  );
}

function useCanvasNodes(selection: ReturnType<typeof useNetworkSelection>, filters: Filters) {
  const nodes = selection.visibleNodes;
  const connected = useMemo(
    () => new Set(selection.edges.flatMap((edge) => [edge.source, edge.target])),
    [selection.edges],
  );
  const selectedKey = selection.selected?.nodeKey;
  const canvasNodes = useMemo(
    () =>
      filters.isolated || nodes.length === 1
        ? nodes
        : nodes.filter((node) => connected.has(node.nodeKey) || node.nodeKey === selectedKey),
    [filters.isolated, nodes, connected, selectedKey],
  );
  const associations = selection.edges.filter(
    (edge) => edge.edgeType !== "COURSE_MEMBERSHIP",
  ).length;
  return { nodes, connected, canvasNodes, associations };
}
