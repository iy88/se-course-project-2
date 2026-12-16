import { useMemo, useState } from "react";
import type { StatisticsPeriod } from "../api";
import { DailyTrendChart } from "../components/DailyTrendChart";
import {
  StatisticsCard,
  StatisticsCardDetail,
  StatisticsCardValue,
  type StatisticsCardQuery,
} from "../components/StatisticsCard";
import { StatisticsFailureState } from "../components/StatisticsFailureState";
import { FeedbackIcon, ModelIcon, StudentsIcon, VisitsIcon } from "../components/StatisticsIcons";
import { StatisticsLayout } from "../components/StatisticsLayout";
import { StatisticsPeriodPicker } from "../components/StatisticsPeriodPicker";
import { LoadingScreen } from "../components/StatusPanel";
import { useFeedbackStatistics, useLearningStatistics } from "../hooks/use-admin-statistics";
import { useModelUsageSummary } from "../hooks/use-model-usage";
import { groupedCountText, statisticsPeriodLabels } from "../labels";
import { learningVisitSeries } from "../statistics-series";
import { statisticsFailure } from "../statistics-failure";
import { completeDailyBuckets, periodWindow } from "../statistics-time";

type CardProps = { period: StatisticsPeriod; requestRevision: number };

type ReadableQuery = {
  isPending: boolean;
  isError: boolean;
  error: unknown;
  refetch: () => Promise<unknown>;
};

/** Each card maps its own read onto one of three exclusive states; a failure never keeps a value. */
function cardQuery(query: ReadableQuery, fallback: string): StatisticsCardQuery {
  return {
    state: query.isPending ? "loading" : query.isError ? "failed" : "ready",
    ...(query.isError ? { failure: statisticsFailure(query.error, fallback) } : {}),
    onRetry: () => {
      void query.refetch();
    },
  };
}

function ActiveStudentsCard({ period, requestRevision }: CardProps) {
  const learning = useLearningStatistics(period, requestRevision);
  return (
    <StatisticsCard
      icon={<StudentsIcon />}
      label="活跃学生"
      hint="周期内产生学习访问的去重学生数；每日人数不能相加当周期人数。"
      link={{ to: "/statistics/learning", label: "查看学习统计" }}
      query={cardQuery(learning, "活跃学生加载失败，请重试。")}
    >
      {learning.data === undefined ? null : (
        <StatisticsCardValue>{groupedCountText(learning.data.activeStudents)}</StatisticsCardValue>
      )}
    </StatisticsCard>
  );
}

function VisitsCard({ period, requestRevision }: CardProps) {
  const learning = useLearningStatistics(period, requestRevision);
  const data = learning.data;
  return (
    <StatisticsCard
      icon={<VisitsIcon />}
      label="周期访问量"
      hint="课程、节、资料访问次数之和；次数不是人数。"
      link={{ to: "/statistics/learning", label: "查看访问趋势" }}
      query={cardQuery(learning, "访问量加载失败，请重试。")}
    >
      {data === undefined ? null : (
        <>
          <StatisticsCardValue>
            {groupedCountText(data.courseVisits + data.sectionVisits + data.materialVisits)}
          </StatisticsCardValue>
          <StatisticsCardDetail>
            课程 {groupedCountText(data.courseVisits)} · 节 {groupedCountText(data.sectionVisits)} ·
            资料 {groupedCountText(data.materialVisits)}
          </StatisticsCardDetail>
        </>
      )}
    </StatisticsCard>
  );
}

function PendingFeedbackCard({ period, requestRevision }: CardProps) {
  const feedback = useFeedbackStatistics(period, requestRevision);
  const data = feedback.data;
  return (
    <StatisticsCard
      icon={<FeedbackIcon />}
      label="待处理纠错"
      hint="仍待处理的纠错条数；处理入口在反馈处理页。"
      link={{ to: "/statistics/feedback", label: "查看纠错统计" }}
      query={cardQuery(feedback, "纠错统计加载失败，请重试。")}
    >
      {data === undefined ? null : (
        <>
          <StatisticsCardValue>{groupedCountText(data.pending)}</StatisticsCardValue>
          <StatisticsCardDetail>
            处理中 {groupedCountText(data.inProgress)} · 已回复 {groupedCountText(data.replied)} ·
            合计 {groupedCountText(data.total)}
          </StatisticsCardDetail>
        </>
      )}
    </StatisticsCard>
  );
}

function ModelCallsCard({ period, requestRevision }: CardProps) {
  // The usage summary takes an explicit window; a fixed anchor keeps the query key stable between
  // renders and moves only when the period or the refresh revision changes.
  const window = useMemo(() => periodWindow(period, Date.now()), [period, requestRevision]);
  const usage = useModelUsageSummary(window, requestRevision);
  const data = usage.data;
  return (
    <StatisticsCard
      icon={<ModelIcon />}
      label="模型调用 / 失败"
      hint="与所选周期等长的时间窗内的已发送调用及其失败数。"
      link={{ to: "/statistics/model-usage", label: "查看模型用量" }}
      query={cardQuery(usage, "模型用量加载失败，请重试。")}
    >
      {data === undefined ? null : (
        <>
          <StatisticsCardValue>{groupedCountText(data.calls)}</StatisticsCardValue>
          <StatisticsCardDetail>
            失败 {groupedCountText(data.failed)} · 结果不明 {groupedCountText(data.unknown)} ·
            未出站 {groupedCountText(data.prepared)}
          </StatisticsCardDetail>
        </>
      )}
    </StatisticsCard>
  );
}

/** The overview trend uses the same Asia/Shanghai fact-day buckets as the learning page. */
function LearningTrendPanel({ period, requestRevision }: CardProps) {
  const learning = useLearningStatistics(period, requestRevision);
  const daily =
    learning.data === undefined
      ? []
      : completeDailyBuckets(
          learning.data.daily,
          learning.data.from,
          learning.data.to,
          (window) => ({
            ...window,
            activeStudents: 0,
            courseVisits: 0,
            sectionVisits: 0,
            materialVisits: 0,
          }),
        );
  return (
    <section className="panel statistics-panel" aria-labelledby="overview-learning-trend-heading">
      <h3 id="overview-learning-trend-heading">学习趋势</h3>
      {learning.isPending ? <LoadingScreen label="正在加载学习趋势…" /> : null}
      {learning.isError ? (
        <StatisticsFailureState
          failure={statisticsFailure(learning.error, "学习趋势加载失败，请重试。")}
          onRetry={() => void learning.refetch()}
        />
      ) : null}
      {learning.data === undefined || learning.isError ? null : (
        <DailyTrendChart
          caption="课程、节、资料每日访问次数（北京时间）"
          description="接口只返回有访问事实的日段；成功响应中的缺日在前端补为 0，部分日按实际边界展示。"
          buckets={daily}
          series={learningVisitSeries(daily)}
          emptyMessage="该周期没有每日访问数据。"
        />
      )}
    </section>
  );
}

/**
 * The overview reads each metric from the endpoint that owns it. There is no single combined read,
 * so an unavailable endpoint only replaces its own card and never blanks the others.
 */
export function StatisticsOverviewPage() {
  const [period, setPeriod] = useState<StatisticsPeriod>("7d");
  const [requestRevision, setRequestRevision] = useState(0);
  const refresh = () => setRequestRevision((revision) => revision + 1);

  return (
    <StatisticsLayout
      current="/statistics"
      title="统计概览"
      description="每张卡片独立读取，一处暂不可用只影响该卡片。"
    >
      <StatisticsPeriodPicker period={period} onChange={setPeriod} onRefresh={refresh} />
      <div className="statistics-cards">
        <ActiveStudentsCard period={period} requestRevision={requestRevision} />
        <VisitsCard period={period} requestRevision={requestRevision} />
        <PendingFeedbackCard period={period} requestRevision={requestRevision} />
        <ModelCallsCard period={period} requestRevision={requestRevision} />
      </div>
      <LearningTrendPanel period={period} requestRevision={requestRevision} />
      <p className="panel-hint">
        当前周期：{statisticsPeriodLabels[period]}。分桶按北京时间（Asia/Shanghai）自然日切分，
        成功响应中的缺日在前端补为 0，首尾桶只含与窗口相交的部分。
      </p>
    </StatisticsLayout>
  );
}
