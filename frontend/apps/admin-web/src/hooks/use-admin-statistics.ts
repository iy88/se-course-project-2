import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { useMemo } from "react";
import {
  api,
  isUuid,
  type LearningStatistics,
  type LearningDailyBucket,
  type ObjectStatisticsQuery,
  type StatisticsPeriod,
} from "../api";
import { protectedQueryKey } from "../identity";
import type { CatalogCourse, CatalogMaterial } from "../statistics-object-selection";

export const statisticsPeriods: readonly StatisticsPeriod[] = ["7d", "30d"];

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

const catalogPageSize = 100;

type CatalogPage<T> = { items: T[]; page: number; hasNext: boolean };

async function loadCoursePage(page: number): Promise<CatalogPage<CatalogCourse>> {
  const result = await api.adminCatalog.courses({ page, size: catalogPageSize });
  return {
    items: result.items.map(({ courseId, name }) => ({ courseId, name })),
    page,
    hasNext: result.hasNext && result.items.length > 0,
  };
}

async function loadMaterialPage(page: number): Promise<CatalogPage<CatalogMaterial>> {
  const result = await api.adminCatalog.materials({ page, size: catalogPageSize });
  return {
    items: result.items.map(({ materialId, name }) => ({ materialId, name })),
    page,
    hasNext: result.items.length > 0 && result.page * result.size < result.total,
  };
}

function useCatalogPages<T>(
  queryKey: readonly unknown[],
  loadPage: (page: number) => Promise<CatalogPage<T>>,
  enabled: boolean,
) {
  const query = useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam }) => loadPage(pageParam),
    initialPageParam: 1,
    getNextPageParam: (lastPage) => (lastPage.hasNext ? lastPage.page + 1 : undefined),
    enabled,
    retry: false,
  });
  const items = useMemo(() => query.data?.pages.flatMap((page) => page.items) ?? [], [query.data]);
  return {
    items,
    isPending: query.isPending && query.fetchStatus !== "idle",
    isError: query.isError,
    refetch: query.refetch,
    hasNextPage: query.hasNextPage,
    fetchNextPage: query.fetchNextPage,
    isFetchingNextPage: query.isFetchingNextPage,
  };
}

export function courseCatalogQueryKey() {
  return protectedQueryKey(statisticsRoot, "catalog", "courses");
}

export function materialCatalogQueryKey() {
  return protectedQueryKey(statisticsRoot, "catalog", "materials");
}

export function courseDetailQueryKey(courseId: string) {
  return protectedQueryKey(statisticsRoot, "catalog", "course", courseId);
}

export function materialDetailQueryKey(materialId: string) {
  return protectedQueryKey(statisticsRoot, "catalog", "material", materialId);
}

export function useCourseCatalog(enabled = true) {
  return useCatalogPages(courseCatalogQueryKey(), loadCoursePage, enabled);
}

export function useMaterialCatalog(enabled = true) {
  return useCatalogPages(materialCatalogQueryKey(), loadMaterialPage, enabled);
}

export function useCourseDetail(courseId: string | undefined) {
  return useQuery({
    queryKey: courseDetailQueryKey(courseId ?? "none"),
    queryFn: () => api.adminCatalog.course(courseId ?? ""),
    enabled: courseId !== undefined && isUuid(courseId),
    retry: false,
  });
}

export function useMaterialDetail(materialId: string | undefined) {
  return useQuery({
    queryKey: materialDetailQueryKey(materialId ?? "none"),
    queryFn: () => api.adminCatalog.material(materialId ?? ""),
    enabled: materialId !== undefined && isUuid(materialId),
    retry: false,
  });
}

type QuestionCount = { newQuestionCount?: number };
type LearningSummary = Omit<LearningStatistics, "daily"> &
  QuestionCount & { daily: (LearningDailyBucket & QuestionCount)[] };

export function useLearningStatistics(period: StatisticsPeriod, requestRevision: number) {
  return useQuery({
    queryKey: learningStatisticsQueryKey(period, requestRevision),
    queryFn: () => api.request<LearningSummary>("/admin/statistics", { query: { period } }),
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
