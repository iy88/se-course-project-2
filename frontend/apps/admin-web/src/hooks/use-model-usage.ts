import { useMemo, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { api, type ModelCallQuery, type ModelUsageFilters, type ModelUsageSummary } from "../api";
import { protectedQueryKey } from "../identity";
import { defaultWindow, type FilterInput, type ModelOption } from "../model-usage-window";

/** Drops blank filters so the request carries only what the operator selected. */
export function submittedModelUsageFilters(filters: ModelUsageFilters) {
  return {
    from: filters.from,
    to: filters.to,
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

export function modelUsageModelsQueryKey(filters: ModelUsageFilters, requestRevision: number) {
  return protectedQueryKey("model-usage", "models", filters.from, filters.to, requestRevision);
}

/**
 * The summary always covers the whole filtered window; the page of attempts never stands in for it.
 */
export function useModelUsageSummary(filters: ModelUsageFilters, requestRevision: number) {
  return useQuery({
    queryKey: modelUsageSummaryQueryKey(filters, requestRevision),
    queryFn: () => api.adminModelUsage.summary(submittedModelUsageFilters(filters)),
    retry: false,
  });
}

export function useModelCalls(query: ModelCallQuery, requestRevision: number) {
  return useQuery({
    queryKey: modelCallPageQueryKey(query, requestRevision),
    queryFn: () =>
      api.adminModelUsage.calls({
        ...submittedModelUsageFilters(query),
        page: query.page,
        size: query.size,
      }),
    placeholderData: (previousData) => previousData,
    retry: false,
  });
}

/**
 * The model options come from an unfiltered summary of the same window, so switching the current
 * model keeps every model that actually ran. `byModel` is grouped by provider and model.
 */
export function useModelOptions(filters: ModelUsageFilters, requestRevision: number) {
  return useQuery<ModelUsageSummary>({
    queryKey: modelUsageModelsQueryKey(filters, requestRevision),
    queryFn: () => api.adminModelUsage.summary({ from: filters.from, to: filters.to }),
    retry: false,
  });
}

function useModelSelectOptions(applied: ModelUsageFilters, requestRevision: number): ModelOption[] {
  const models = useModelOptions(applied, requestRevision);
  return useMemo(() => {
    const providersByModel = new Map<string, string[]>();
    for (const row of models.data?.byModel ?? []) {
      const providers = providersByModel.get(row.model) ?? [];
      if (!providers.includes(row.provider)) providers.push(row.provider);
      providersByModel.set(row.model, providers);
    }
    const options: ModelOption[] = [...providersByModel.entries()]
      .sort(([left], [right]) => left.localeCompare(right))
      .map(([model, providers]) => ({
        value: model,
        label: providers.length > 1 ? `${model}（${providers.join(" / ")}）` : model,
      }));
    if (applied.model && !providersByModel.has(applied.model)) {
      options.unshift({ value: applied.model, label: applied.model });
    }
    return options;
  }, [models.data, applied.model]);
}

/**
 * Applied filter state for the model usage page. `apply` reports whether the window was usable so
 * the caller can reset table paging and expanded rows only for a query it actually issued.
 */
export function useModelUsageFilters() {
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
    setApplied({
      from: values.from,
      to: values.to,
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
    setApplied(defaultWindow());
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
  }

  function refresh() {
    setRequestRevision((revision) => revision + 1);
  }

  return { applied, options, formVersion, windowError, requestRevision, apply, clear, refresh };
}
