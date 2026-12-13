import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import {
  api,
  isUuid,
  type StatisticsFilters,
  type StatisticsObjectType,
  type StatisticsPeriod,
} from "../api";
import { protectedQueryKey } from "../identity";

export const statisticsPeriods: readonly StatisticsPeriod[] = ["7d", "30d"];
export const statisticsObjectTypes: readonly StatisticsObjectType[] = [
  "course",
  "section",
  "material",
];

export const defaultStatisticsFilters: StatisticsFilters = { period: "7d" };

/** Raw form input; the page decides whether the object dimension is usable. */
export type StatisticsFilterInput = {
  period: StatisticsPeriod;
  objectType?: StatisticsObjectType;
  objectId?: string;
};

/** Drops blank object filters so the request carries only a selected dimension. */
export function submittedStatisticsFilters(filters: StatisticsFilters) {
  return {
    period: filters.period,
    ...(filters.objectType ? { objectType: filters.objectType } : {}),
    ...(filters.objectId ? { objectId: filters.objectId } : {}),
  };
}

export function adminStatisticsQueryKey(filters: StatisticsFilters, requestRevision: number) {
  return protectedQueryKey("statistics", submittedStatisticsFilters(filters), requestRevision);
}

export function useAdminStatistics(filters: StatisticsFilters, requestRevision: number) {
  return useQuery({
    queryKey: adminStatisticsQueryKey(filters, requestRevision),
    queryFn: () => api.adminStatistics.read(submittedStatisticsFilters(filters)),
    retry: false,
  });
}

/**
 * The contract treats the object filters as one pair: a type without an identifier (or the reverse)
 * is not a dimension, and the identifier must already look like the UUID the API accepts. Checking
 * here keeps an obviously invalid value from becoming a request.
 */
export function statisticsFilterError(values: StatisticsFilterInput): string | undefined {
  const objectId = values.objectId?.trim();
  if (values.objectType && !objectId) {
    return "选择对象类型后请填写对象 ID。";
  }
  if (objectId && !values.objectType) {
    return "填写对象 ID 前请先选择对象类型。";
  }
  if (objectId && !isUuid(objectId)) {
    return "对象 ID 需为 UUID 格式。";
  }
  return undefined;
}

/** Applied filter state for the statistics page; only an accepted query bumps the revision. */
export function useStatisticsFilters() {
  const [applied, setApplied] = useState<StatisticsFilters>(defaultStatisticsFilters);
  const [requestRevision, setRequestRevision] = useState(0);
  const [formVersion, setFormVersion] = useState(0);
  const [filterError, setFilterError] = useState<string>();

  function apply(values: StatisticsFilterInput): boolean {
    const rejected = statisticsFilterError(values);
    if (rejected) {
      setFilterError(rejected);
      return false;
    }
    const objectId = values.objectId?.trim();
    setFilterError(undefined);
    setApplied(
      values.objectType && objectId
        ? { period: values.period, objectType: values.objectType, objectId }
        : { period: values.period },
    );
    // Reload even when the operator submits the same period and dimension again.
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
    return true;
  }

  function clear() {
    setFilterError(undefined);
    setApplied(defaultStatisticsFilters);
    setRequestRevision((revision) => revision + 1);
    setFormVersion((version) => version + 1);
  }

  function refresh() {
    setRequestRevision((revision) => revision + 1);
  }

  return { applied, formVersion, filterError, requestRevision, apply, clear, refresh };
}
