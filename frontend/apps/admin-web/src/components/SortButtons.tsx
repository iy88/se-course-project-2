export type SortDirection = "asc" | "desc";
export type SortState<Field extends string> = { field: Field; direction: SortDirection };

export function SortButtons<Field extends string>({
  field,
  label,
  sort,
  onSort,
}: {
  field: Field;
  label: string;
  sort?: SortState<Field>;
  onSort: (next?: SortState<Field>) => void;
}) {
  const active = sort?.field === field ? sort.direction : undefined;
  return (
    <span className="sort-heading">
      {label}
      <span className="sort-buttons">
        <button
          type="button"
          className={active === "asc" ? "sort-button is-active" : "sort-button"}
          aria-label={`${label}升序`}
          aria-description="可排序"
          aria-pressed={active === "asc"}
          onClick={() => onSort(active === "asc" ? undefined : { field, direction: "asc" })}
        >
          ▲
        </button>
        <button
          type="button"
          className={active === "desc" ? "sort-button is-active" : "sort-button"}
          aria-label={`${label}降序`}
          aria-description="可排序"
          aria-pressed={active === "desc"}
          onClick={() => onSort(active === "desc" ? undefined : { field, direction: "desc" })}
        >
          ▼
        </button>
      </span>
    </span>
  );
}
