import { formatUpdateTime, type SemanticGraph } from "./api";

type Props = {
  availability: SemanticGraph["networkAvailability"];
  computedAt: string | null;
  more: boolean;
  busy: boolean;
  onMore: () => void;
};

export function NetworkLegend({ availability, computedAt, more, busy, onMore }: Props) {
  return (
    <footer className="semantic-legend">
      <ul aria-label="图例">
        <li>
          <i className="semantic-mark course" />
          课程
        </li>
        <li>
          <i className="semantic-mark section" />节
        </li>
        <li>
          <i className="semantic-mark local" />
          同课关联
        </li>
        <li>
          <i className="semantic-mark cross" />
          跨课关联
        </li>
        <li>
          <i className="semantic-mark membership" />
          结构归属
        </li>
      </ul>
      <div className="semantic-legend-foot">
        <p>连线表示内容相关，与先修顺序无关。</p>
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
