import type { Ref } from "react";
import type { Identity } from "../../identity";
import type { SemanticNode } from "./api";
import type { Filters } from "./model";
import { NetworkSearch } from "./NetworkSearch";

type Props = {
  identity: Identity;
  nodes: SemanticNode[];
  count: number;
  isolated: number;
  filters: Filters;
  minimum: number;
  listButton: Ref<HTMLButtonElement>;
  listOpen: boolean;
  onList: () => void;
  onFilter: (filters: Filters) => void;
  onResult?: (node: SemanticNode) => void;
};

export function NetworkControls({
  identity,
  nodes,
  count,
  isolated,
  filters,
  minimum,
  listButton,
  listOpen,
  onList,
  onFilter,
  onResult,
}: Props) {
  const sections = nodes.some((node) => node.nodeType === "SECTION");
  return (
    <div className="semantic-controls">
      <span className="semantic-count" aria-live="polite">
        {nodes.length} {sections ? "个节点" : "门课程"} · {count} 条关联
      </span>
      {onResult && <NetworkSearch identity={identity} nodes={nodes} onResult={onResult} />}
      <button
        type="button"
        className="semantic-list-toggle"
        ref={listButton}
        aria-expanded={listOpen}
        onClick={onList}
        aria-label={listOpen ? "收起节点列表" : "打开节点列表"}
      >
        <svg
          aria-hidden="true"
          width="17"
          height="17"
          viewBox="0 0 24 24"
          stroke="currentColor"
          strokeWidth="2"
          strokeLinecap="round"
        >
          <path d="M8 5h13M8 12h13M8 19h13M3 5h.5M3 12h.5M3 19h.5" />
        </svg>
        <span>{sections ? "节点列表" : "课程列表"}</span>
      </button>
      <NetworkFilters
        sections={sections}
        isolated={isolated}
        minimum={minimum}
        filters={filters}
        onFilter={onFilter}
      />
    </div>
  );
}

function NetworkFilters({
  sections,
  isolated,
  minimum,
  filters,
  onFilter,
}: Pick<Props, "isolated" | "minimum" | "filters" | "onFilter"> & { sections: boolean }) {
  return (
    <details
      className="semantic-filters"
      onKeyDown={(event) => {
        if (event.key === "Escape") {
          event.currentTarget.open = false;
          event.currentTarget.querySelector("summary")?.focus();
          event.stopPropagation();
        }
      }}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) event.currentTarget.open = false;
      }}
    >
      <summary>
        <svg
          aria-hidden="true"
          width="17"
          height="17"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.8"
          strokeLinecap="round"
        >
          <path d="M3 7h4m5 0h9M3 17h9m5 0h4" />
          <circle cx="9.5" cy="7" r="2.5" />
          <circle cx="14.5" cy="17" r="2.5" />
        </svg>
        图谱筛选
      </summary>
      <div className="semantic-filter-fields">
        <label className="semantic-strength">
          <span>
            关联强度 <output>{filters.strength.toFixed(2)}</output>
          </span>
          <input
            type="range"
            min={minimum}
            max={1}
            step={0.01}
            value={filters.strength}
            onChange={(event) =>
              onFilter({ ...filters, strength: event.currentTarget.valueAsNumber })
            }
          />
        </label>
        {sections && (
          <div className="semantic-edge-toggles" role="group" aria-label="关联类型">
            <label>
              <input
                type="checkbox"
                checked={filters.local}
                onChange={(event) => onFilter({ ...filters, local: event.currentTarget.checked })}
              />
              同课关联
            </label>
            <label>
              <input
                type="checkbox"
                checked={filters.cross}
                onChange={(event) => onFilter({ ...filters, cross: event.currentTarget.checked })}
              />
              跨课关联
            </label>
          </div>
        )}
        {isolated > 0 && (
          <label>
            <input
              type="checkbox"
              checked={filters.isolated}
              onChange={(event) => onFilter({ ...filters, isolated: event.currentTarget.checked })}
            />
            显示未关联节点（{isolated}）
          </label>
        )}
      </div>
    </details>
  );
}
