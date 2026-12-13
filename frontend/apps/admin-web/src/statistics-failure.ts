import { ApiError } from "@project2/api-client";
import { apiStatusMessage } from "./messages";

/**
 * Why one statistics read failed. A dependency outage, a refused query, a missing object and an
 * ordinary error each ask the operator to do something else, and none of them may ever be drawn as
 * a measured zero.
 */
export type StatisticsFailureKind = "unavailable" | "refused" | "not-found" | "error";

export type StatisticsFailure = { kind: StatisticsFailureKind; message: string };

export function statisticsFailure(error: unknown, fallback: string): StatisticsFailure {
  if (error instanceof ApiError) {
    switch (error.status) {
      case 503:
        return { kind: "unavailable", message: "统计暂不可用，请稍后重试。" };
      case 400:
        return { kind: "refused", message: "查询条件无效，请检查后重试。" };
      case 403:
        return { kind: "refused", message: "当前账号没有此操作权限。" };
      case 404:
        return { kind: "not-found", message: "对象不存在或已不可查看。" };
      default:
        break;
    }
  }
  return { kind: "error", message: apiStatusMessage(error, fallback) };
}

/** Headline a card or panel prints for a failed read; the detail sentence follows it. */
export function failureHeadline(failure: StatisticsFailure): string {
  switch (failure.kind) {
    case "unavailable":
      return "暂不可用";
    case "not-found":
      return "对象不存在";
    case "refused":
      return "无法查询";
    default:
      return "加载失败";
  }
}
