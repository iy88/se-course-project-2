import { useRef, type RefObject } from "react";
import type { Identity } from "../../identity";
import type { SemanticNode } from "./api";
import type { Filters } from "./model";
import { NetworkSearch } from "./NetworkSearch";

type Props = {
  identity: Identity;
  nodes: SemanticNode[];
  courseId?: string;
  selected?: SemanticNode;
  filters: Filters;
  minimum: number;
  fullscreen: boolean;
  onFullscreen: () => void;
  onFilter: (filters: Filters) => void;
  onScope: (courseId?: string, sectionId?: string) => void;
  onResult: (node: SemanticNode) => void;
  onReset: () => void;
};

export function NetworkControls({
  identity,
  nodes,
  courseId,
  selected,
  filters,
  minimum,
  fullscreen,
  onFullscreen,
  onFilter,
  onScope,
  onResult,
  onReset,
}: Props) {
  const filterPanel = useRef<HTMLDetailsElement>(null);
  const scope = useRef<HTMLSelectElement>(null);
  const courses = new Map(nodes.map((node) => [node.courseId, node.courseTitle]));
  if (courseId && !courses.has(courseId)) courses.set(courseId, "当前课程");

  return (
    <div className="semantic-controls">
      <div className="semantic-toolbar">
        <div className="semantic-mode" role="group" aria-label="网络模式">
          <button type="button" aria-pressed={!courseId} onClick={() => onScope()}>
            课程网络
          </button>
          <button
            type="button"
            aria-pressed={Boolean(courseId)}
            onClick={() => {
              if (courseId) return;
              if (selected) onScope(selected.courseId);
              else {
                if (filterPanel.current) filterPanel.current.open = true;
                scope.current?.focus();
              }
            }}
          >
            章节网络
          </button>
        </div>
        <NetworkSearch identity={identity} nodes={nodes} onResult={onResult} />
        <div className="semantic-toolbar-actions">
          <button type="button" className="button button-secondary" onClick={onReset}>
            重置视图
          </button>
          <button
            type="button"
            className="button button-secondary semantic-fullscreen"
            onClick={onFullscreen}
          >
            <svg
              aria-hidden="true"
              width="16"
              height="16"
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.8"
            >
              <path
                d={
                  fullscreen
                    ? "M3 8h5V3m13 5h-5V3M3 16h5v5m13-5h-5v5"
                    : "M8 3H3v5m13-5h5v5M8 21H3v-5m13 5h5v-5"
                }
              />
            </svg>
            {fullscreen ? "退出全屏" : "全屏"}
          </button>
        </div>
      </div>
      <NetworkFilters
        {...{ filterPanel, scope, courseId, courses, filters, minimum, onFilter, onScope }}
      />
    </div>
  );
}

type FilterProps = Pick<Props, "courseId" | "filters" | "minimum" | "onFilter" | "onScope"> & {
  filterPanel: RefObject<HTMLDetailsElement | null>;
  scope: RefObject<HTMLSelectElement | null>;
  courses: Map<string, string>;
};

function NetworkFilters({
  filterPanel,
  scope,
  courseId,
  courses,
  filters,
  minimum,
  onFilter,
  onScope,
}: FilterProps) {
  const strength = Math.max(minimum, filters.strength);
  return (
    <details className="semantic-filters" ref={filterPanel}>
      <summary>图谱筛选</summary>
      <div className="semantic-filter-fields">
        <label className="semantic-scope">
          课程范围
          <select
            ref={scope}
            value={courseId ?? ""}
            onChange={(event) => onScope(event.currentTarget.value || undefined)}
          >
            <option value="">全站课程</option>
            {[...courses].map(([id, title]) => (
              <option key={id} value={id}>
                {title}
              </option>
            ))}
          </select>
        </label>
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
        <label className="semantic-strength">
          <span>
            关联强度 <output>{strength.toFixed(2)}</output>
          </span>
          <input
            type="range"
            min={minimum}
            max={1}
            step={0.01}
            value={strength}
            onChange={(event) =>
              onFilter({ ...filters, strength: event.currentTarget.valueAsNumber })
            }
          />
        </label>
      </div>
    </details>
  );
}
