import type { StatisticsPeriod } from "../api";
import { periodWindow } from "../statistics-time";
import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import {
  modelUsage,
  type ModelCallQuery,
  type ModelUsageFilters,
  type ModelUsageSummary,
} from "../model-usage-api";
import { protectedQueryKey } from "../identity";
import {
  defaultWindow,
  windowInputValue,
  modelOptionLabel,
  modelOptionValue,
  type FilterInput,
  type ModelOption,
} from "../model-usage-window";

/** Drops blank filters so the request carries only what the operator selected. */
export function submittedModelUsageFilters(filters: ModelUsageFilters) {
  return {
    from: filters.from,
    to: filters.to,
    ...(filters.provider ? { provider: filters.provider } : {}),
    ...(filters.model ? { model: filters.model } : {}),
    ...(filters.purpose ? { purpose: filters.purpose } : {}),
    ...(filters.outcome ? { outcome: filters.outcome } : {}),
  };
}

export function modelUsageSummaryQueryKey(filters: ModelUsageFilters, requestRevision: number) {
  return protectedQueryKey(
    "model-usage",
    "summary",
    submittedModelUsageFilters(filters),
    requestRevision,
  );
}

export function modelCallPageQueryKey(query: ModelCallQuery, requestRevision: number) {
  return protectedQueryKey(
    "model-usage",
    "calls",
    submittedModelUsageFilters(query),
    { page: query.page, size: query.size },
    requestRevision,
  );
}

/**
 * The summary always covers the whole filtered window; the page of attempts never stands in for it.
 */
export function useModelUsageSummary(filters: ModelUsageFilters, requestRevision: number) {
  return useQuery({
    queryKey: modelUsageSummaryQueryKey(filters, requestRevision),
    queryFn: () => modelUsage.summary(submittedModelUsageFilters(filters)),
    retry: false,
  });
}

export function useModelCalls(query: ModelCallQuery, requestRevision: number) {
  return useQuery({
    queryKey: modelCallPageQueryKey(query, requestRevision),
    queryFn: () =>
      modelUsage.calls({
        ...submittedModelUsageFilters(query),
        page: query.page,
        size: query.size,
      }),
    retry: false,
  });
}

/**
 * The model options come from an unfiltered summary of the same window, so switching the current
 * filter keeps every provider+model pair that actually ran. `byModel` is grouped by pair.
 */
export function useModelOptions(filters: ModelUsageFilters, requestRevision: number) {
  const window = { from: filters.from, to: filters.to };
  return useQuery<ModelUsageSummary>({
    queryKey: modelUsageSummaryQueryKey(window, requestRevision),
    queryFn: () => modelUsage.summary(window),
    retry: false,
  });
}

function useModelSelectOptions(applied: ModelUsageFilters, requestRevision: number): ModelOption[] {
  const models = useModelOptions(applied, requestRevision);
  return useMemo(() => {
    const byPair = new Map<string, ModelOption>();
    for (const row of models.data?.byModel ?? []) {
      const value = modelOptionValue(row.provider, row.model);
      if (!byPair.has(value)) {
        byPair.set(value, {
          value,
          provider: row.provider,
          model: row.model,
          label: modelOptionLabel(row.provider, row.model),
        });
      }
    }
    const options = [...byPair.values()].sort(
      (left, right) =>
        left.model.localeCompare(right.model) || left.provider.localeCompare(right.provider),
    );
    if (applied.model) {
      const appliedProvider = applied.provider ?? "";
      const selectedValue = modelOptionValue(appliedProvider, applied.model);
      if (!byPair.has(selectedValue)) {
        options.unshift({
          value: selectedValue,
          provider: appliedProvider,
          model: applied.model,
          label: appliedProvider ? modelOptionLabel(appliedProvider, applied.model) : applied.model,
        });
      }
    }
    return options;
  }, [models.data, applied.provider, applied.model]);
}

/**
 * Applied filter state for the model usage page. `apply` reports whether the window was usable so
 * the caller can reset table paging and expanded rows only for a query it actually issued.
 */
export function useModelUsageFilters() {
  const [period, setPeriod] = useState<StatisticsPeriod | undefined>("24h");
  const [applied, setApplied] = useState<ModelUsageFilters>(defaultWindow);
  const [requestRevision, setRequestRevision] = useState(0);
  const [formVersion, setFormVersion] = useState(0);
  const [windowError, setWindowError] = useState<string>();
  const options = useModelSelectOptions(applied, requestRevision);

  function apply(values: FilterInput): boolean {
    if (!values.from || !values.to) {
      setWindowError("请选择开始时间和结束时间。");
      return false;
    }
    if (Date.parse(values.from) >= Date.parse(values.to)) {
      setWindowError("结束时间必须晚于开始时间。");
      return false;
    }
    setWindowError(undefined);
    const preset =
      period &&
      windowInputValue(values.from) === windowInputValue(applied.from) &&
      windowInputValue(values.to) === windowInputValue(applied.to)
        ? period
        : undefined;
    setPeriod(preset);
    setApplied({
      from: values.from,
      to: values.to,
      ...(preset ? periodWindow(preset, Date.now()) : {}),
      ...(values.provider ? { provider: values.provider } : {}),
      ...(values.model ? { model: values.model } : {}),
      ...(values.purpose ? { purpose: values.purpose } : {}),
      ...(values.outcome ? { outcome: values.outcome } : {}),
    });
    // Reload even when the operator submits the same window and filters again.
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
    return true;
  }

  function clear() {
    setWindowError(undefined);
    setPeriod("24h");
    setApplied(defaultWindow());
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
  }

  function selectPeriod(value: StatisticsPeriod) {
    setPeriod(value);
    setWindowError(undefined);
    setApplied({ ...applied, ...periodWindow(value, Date.now()) });
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
  }

  function refresh() {
    if (period) {
      selectPeriod(period);
      return;
    }
    setRequestRevision((revision) => revision + 1);
  }

  return {
    period,
    selectPeriod,
    applied,
    options,
    formVersion,
    windowError,
    requestRevision,
    apply,
    clear,
    refresh,
  };
}
