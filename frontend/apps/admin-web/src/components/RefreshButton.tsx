export function RefreshButton({ onClick }: { onClick: () => void }) {
  return (
    <button
      type="button"
      className="button icon-button filters-refresh"
      aria-label="刷新"
      onClick={onClick}
    >
      <svg
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
        aria-hidden="true"
      >
        <path d="M20 11a8.1 8.1 0 0 0-15.5-3M4 4v4h4M4 13a8.1 8.1 0 0 0 15.5 3M20 20v-4h-4" />
      </svg>
    </button>
  );
}
