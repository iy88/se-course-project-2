import type { LearningDailyBucket } from "./api";
import type { TrendSeries } from "./components/DailyTrendChart";

/** Daily visit measures from the API buckets, shared by the learning page and overview chart. */
export function learningVisitSeries(daily: readonly LearningDailyBucket[]): TrendSeries[] {
  return [
    {
      key: "courseVisits",
      label: "课程访问",
      tone: "course",
      values: daily.map((bucket) => bucket.courseVisits),
    },
    {
      key: "sectionVisits",
      label: "节访问",
      tone: "section",
      values: daily.map((bucket) => bucket.sectionVisits),
    },
    {
      key: "materialVisits",
      label: "资料访问",
      tone: "material",
      values: daily.map((bucket) => bucket.materialVisits),
    },
  ];
}

/** Daily active students stay on their own scale; they are never added to visit counts. */
export function learningStudentSeries(daily: readonly LearningDailyBucket[]): TrendSeries[] {
  return [
    {
      key: "activeStudents",
      label: "活跃学生",
      tone: "students",
      values: daily.map((bucket) => bucket.activeStudents),
    },
  ];
}
