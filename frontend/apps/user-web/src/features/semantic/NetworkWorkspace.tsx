import { useState } from "react";
import type { Identity } from "../../identity";
import type { GraphScope, SemanticGraph } from "./api";
import type { Filters } from "./model";
import { NetworkControls } from "./NetworkControls";
import { NetworkInspector } from "./NetworkInspector";
import { NetworkLegend } from "./NetworkLegend";
import { NetworkStage } from "./NetworkStage";
import { useExpansions } from "./use-expansions";
import { useFullscreen } from "./use-fullscreen";
import { useNetworkSelection } from "./use-network-selection";

const defaultFilters: Filters = { local: true, cross: true, strength: 0.75 };

type Props = {
  root: SemanticGraph;
  scope: GraphScope;
  identity: Identity;
  refresh: (changed: boolean) => void;
};

export function NetworkWorkspace({ root, scope, identity, refresh }: Props) {
  const [filters, setFilters] = useState(defaultFilters);
  const expansions = useExpansions(identity, root, refresh);
  const selection = useNetworkSelection(root, scope, filters, expansions.groups);
  const fullscreen = useFullscreen(selection.close);
  const pageGroup = expansions.groups.get("root");
  const more = pageGroup ? pageGroup.pages.at(-1)?.nextCursor : root.nextCursor;
  const nodes = selection.visibleNodes;
  return (
    <div
      ref={fullscreen.workspace}
      className={`semantic-workspace${fullscreen.fallback ? " semantic-expanded" : ""}`}
    >
      <NetworkControls
        identity={identity}
        nodes={nodes}
        courseId={scope.courseId}
        selected={selection.selected}
        filters={filters}
        minimum={root.minimumSimilarity}
        fullscreen={fullscreen.active}
        onFullscreen={() => void fullscreen.toggle()}
        onFilter={setFilters}
        onScope={selection.setScope}
        onResult={selection.searchPick}
        onReset={() => {
          setFilters(defaultFilters);
          selection.reset();
          expansions.reset();
        }}
      />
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
        <NetworkStage
          courseId={scope.courseId}
          availability={root.networkAvailability}
          nodes={nodes}
          edges={selection.edges}
          selection={selection.selected?.nodeKey ?? null}
          resetKey={selection.resetKey}
          focusNode={selection.focusNode}
          pick={selection.pick}
          open={selection.open}
        />
        {nodes.length ? (
          <NetworkInspector
            scope={scope}
            nodes={selection.nodes}
            edges={selection.edges}
            selected={selection.selected}
            showDetails={selection.detailOpen}
            hasProjection={Boolean(root.projectionId)}
            expansions={expansions}
            locate={selection.locate}
            onClose={selection.close}
          />
        ) : null}
      </div>
      <NetworkLegend
        availability={root.networkAvailability}
        computedAt={root.computedAt}
        busy={expansions.busy}
        more={Boolean(more)}
        onMore={() => void expansions.load("root", scope, true)}
      />
    </div>
  );
}
