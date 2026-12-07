/** Page size and ordering selectors, shared by the list entries so both behave the same way. */
export function ListControls<T extends string>({
  size,
  sort,
  sizes,
  sorts,
  onSize,
  onSort,
  sortLabelOf,
}: {
  size: number;
  sort: T;
  sizes: readonly number[];
  sorts: readonly T[];
  onSize: (next: number) => void;
  onSort: (next: T) => void;
  sortLabelOf: (value: T) => string;
}) {
  return (
    <div className="filters">
      <label className="field">
        <span>每页</span>
        <select value={String(size)} onChange={(event) => onSize(Number(event.target.value))}>
          {sizes.map((value) => (
            <option key={value} value={value}>
              {value}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>排序</span>
        <select value={sort} onChange={(event) => onSort(event.target.value as T)}>
          {sorts.map((value) => (
            <option key={value} value={value}>
              {sortLabelOf(value)}
            </option>
          ))}
        </select>
      </label>
    </div>
  );
}
