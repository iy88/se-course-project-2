export function Pagination({
  page,
  size,
  total,
  onPage,
  sizes,
  onSize,
}: {
  page: number;
  size: number;
  total: number;
  onPage: (next: number) => void;
  sizes?: readonly number[];
  onSize?: (next: number) => void;
}) {
  const pageCount = Math.max(1, Math.ceil(total / size));
  return (
    <div className="pagination">
      {sizes && onSize ? (
        <label className="page-size">
          <span>每页</span>
          <select value={String(size)} onChange={(event) => onSize(Number(event.target.value))}>
            {sizes.map((value) => (
              <option key={value} value={value}>
                {value}
              </option>
            ))}
          </select>
        </label>
      ) : null}
      <div className="pagination-controls">
        <button
          type="button"
          className="button"
          disabled={page <= 1}
          onClick={() => onPage(page - 1)}
        >
          上一页
        </button>
        <span className="pagination-status">
          第 {page} / {pageCount} 页，共 {total} 条
        </span>
        <button
          type="button"
          className="button"
          disabled={page >= pageCount}
          onClick={() => onPage(page + 1)}
        >
          下一页
        </button>
      </div>
    </div>
  );
}
