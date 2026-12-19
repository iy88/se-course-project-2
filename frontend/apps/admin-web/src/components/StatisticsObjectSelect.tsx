import { useId } from "react";
import type { SelectOption } from "../statistics-object-selection";

type LoadNext = {
  hasNextPage: boolean;
  isFetchingNextPage: boolean;
  onLoadNext: () => void;
};

export function ObjectSelect({
  label,
  value,
  options,
  placeholder,
  loading = false,
  loadingLabel,
  disabled = false,
  loadNext,
  onChange,
}: {
  label: string;
  value: string;
  options: readonly SelectOption[];
  placeholder: string;
  loading?: boolean;
  loadingLabel?: string;
  disabled?: boolean;
  loadNext?: LoadNext;
  onChange: (value: string) => void;
}) {
  const id = useId();
  return (
    <div className="field field-wide">
      <label htmlFor={id}>{label}</label>
      <select
        id={id}
        value={value}
        disabled={disabled || loading}
        onChange={(event) => onChange(event.currentTarget.value)}
      >
        {value === "" ? (
          <option value="">{loading ? (loadingLabel ?? placeholder) : placeholder}</option>
        ) : null}
        {options.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
      {loadNext?.hasNextPage ? (
        <button
          type="button"
          className="link-button"
          disabled={loadNext.isFetchingNextPage}
          onClick={loadNext.onLoadNext}
        >
          {loadNext.isFetchingNextPage ? "正在加载下一页…" : "加载下一页"}
        </button>
      ) : null}
    </div>
  );
}
