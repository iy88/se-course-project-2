import { useQuery } from "@tanstack/react-query";
import {
  api,
  type ObjectStatisticsQuery,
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

const statisticsRoot = "statistics";

/**
 * Every statistics read has its own query, so one failing endpoint only replaces the block that
 * read it. `requestRevision` forces a fresh read even when the filters did not change.
 */
export function learningStatisticsQueryKey(period: StatisticsPeriod, requestRevision: number) {
  return protectedQueryKey(statisticsRoot, "learning", period, requestRevision);
}

export function feedbackStatisticsQueryKey(period: StatisticsPeriod, requestRevision: number) {
  return protectedQueryKey(statisticsRoot, "feedback", period, requestRevision);
}

export function objectStatisticsQueryKey(query: ObjectStatisticsQuery, requestRevision: number) {
  return protectedQueryKey(
    statisticsRoot,
    "object",
    query.period,
    query.objectType,
    query.objectId,
    requestRevision,
  );
}

export function useLearningStatistics(period: StatisticsPeriod, requestRevision: number) {
  return useQuery({
    queryKey: learningStatisticsQueryKey(period, requestRevision),
    queryFn: () => api.adminStatistics.learning(period),
    retry: false,
  });
}

export function useFeedbackStatistics(period: StatisticsPeriod, requestRevision: number) {
  return useQuery({
    queryKey: feedbackStatisticsQueryKey(period, requestRevision),
    queryFn: () => api.adminStatistics.feedback(period),
    retry: false,
  });
}

/** The single-object read runs for the one object a page has already resolved. */
export function useObjectStatistics(query: ObjectStatisticsQuery, requestRevision: number) {
  return useQuery({
    queryKey: objectStatisticsQueryKey(query, requestRevision),
    queryFn: () => api.adminStatistics.object(query),
    retry: false,
  });
}
