import { useState } from "react";
import {
  isUuid,
  type ObjectDailyBucket,
  type ObjectStatistics,
  type StatisticsObjectType,
  type StatisticsPeriod,
} from "../api";
import { DailyTrendChart, type TrendSeries } from "../components/DailyTrendChart";
import { StatisticsFailureState } from "../components/StatisticsFailureState";
import { StatisticsLayout } from "../components/StatisticsLayout";
import { StatisticsMetric } from "../components/StatisticsMetric";
import { StatisticsPeriodPicker } from "../components/StatisticsPeriodPicker";
import { StatisticsWindowNote } from "../components/StatisticsWindowNote";
import { LoadingScreen } from "../components/StatusPanel";
import { useObjectStatistics } from "../hooks/use-admin-statistics";
import { groupedCountText, statisticsObjectTypeLabels } from "../labels";
import { statisticsFailure } from "../statistics-failure";

const objectTypes: readonly StatisticsObjectType[] = ["course", "section", "material"];

function initialSelection(): { objectType: StatisticsObjectType; objectId: string } | undefined {
  const search = new URLSearchParams(window.location.search);
  const type = search.get("objectType");
  const id = search.get("objectId") ?? "";
  if (type !== null && (objectTypes as readonly string[]).includes(type) && isUuid(id)) {
    return { objectType: type as StatisticsObjectType, objectId: id };
  }
  return undefined;
}

function visitSeries(daily: readonly ObjectDailyBucket[]): TrendSeries[] {
  return [
    {
      key: "visits",
      label: "每日访问次数",
      tone: "course",
      values: daily.map((bucket) => bucket.visits),
    },
  ];
}

function ObjectReport({
  query,
  period,
  requestRevision,
}: {
  query: { objectType: StatisticsObjectType; objectId: string };
  period: StatisticsPeriod;
  requestRevision: number;
}) {
  const statistics = useObjectStatistics({ period, ...query }, requestRevision);
  if (statistics.isPending) {
    return <LoadingScreen label="正在加载对象统计…" />;
  }
  if (statistics.isError) {
    return (
      <StatisticsFailureState
        failure={statisticsFailure(statistics.error, "对象统计加载失败，请重试。")}
        onRetry={() => void statistics.refetch()}
      />
    );
  }
  return statistics.data === undefined ? null : <ObjectMetrics data={statistics.data} />;
}

function ObjectMetrics({ data }: { data: ObjectStatistics }) {
  return (
    <>
      <section className="panel statistics-panel">
        <h3>{statisticsObjectTypeLabels[data.objectType]}</h3>
        <dl className="summary-grid">
          <StatisticsMetric label="累计去重学生" value={groupedCountText(data.studentsTotal)} />
          <StatisticsMetric label="周期访问次数" value={groupedCountText(data.visitsInPeriod)} />
        </dl>
        <p className="panel-hint">累计人数不受周期影响；周期访问次数与人数不是同一刻度。</p>
      </section>
      <section className="panel statistics-panel">
        <h3>按日访问次数</h3>
        <DailyTrendChart
          caption="按访问发生时间归入 UTC 自然日。"
          buckets={data.daily}
          series={visitSeries(data.daily)}
          emptyMessage="该周期没有访问记录。"
        />
      </section>
      <StatisticsWindowNote from={data.from} to={data.to} asOf={data.asOf} />
    </>
  );
}

/**
 * Object reach. A deep link may carry the object; otherwise the operator picks a type and supplies
 * the identifier, which stays a fallback rather than the primary path.
 */
export function StatisticsObjectsPage() {
  const [period, setPeriod] = useState<StatisticsPeriod>("7d");
  const [requestRevision, setRequestRevision] = useState(0);
  const [selected, setSelected] = useState(() => initialSelection());
  const [type, setType] = useState<StatisticsObjectType>(selected?.objectType ?? "course");
  const [identifier, setIdentifier] = useState(selected?.objectId ?? "");
  const [error, setError] = useState<string>();

  const apply = () => {
    if (!isUuid(identifier.trim())) {
      setError("请输入有效的对象 ID（UUID）。");
      return;
    }
    setError(undefined);
    setSelected({ objectType: type, objectId: identifier.trim() });
  };

  return (
    <StatisticsLayout
      current="/statistics/objects"
      title="对象统计"
      description="按课程、节或资料查看累计去重学生与周期访问趋势。"
    >
      <StatisticsPeriodPicker
        period={period}
        onChange={setPeriod}
        onRefresh={() => setRequestRevision((revision) => revision + 1)}
      />
      <section className="panel statistics-panel">
        <div className="filters">
          <label className="field">
            <span>对象类型</span>
            <select
              value={type}
              onChange={(event) => setType(event.target.value as StatisticsObjectType)}
            >
              {objectTypes.map((value) => (
                <option key={value} value={value}>
                  {statisticsObjectTypeLabels[value]}
                </option>
              ))}
            </select>
          </label>
          <label className="field field-wide">
            <span>对象 ID</span>
            <input
              value={identifier}
              placeholder="从课程或资料详情进入时会自动带入"
              onChange={(event) => setIdentifier(event.target.value)}
            />
          </label>
          <button type="button" className="button button-primary" onClick={apply}>
            查询
          </button>
          <button
            type="button"
            className="button"
            onClick={() => {
              setSelected(undefined);
              setIdentifier("");
              setError(undefined);
            }}
          >
            清除
          </button>
        </div>
        {error === undefined ? null : (
          <p className="notice notice-error" role="alert">
            {error}
          </p>
        )}
        {selected === undefined ? (
          <p className="panel-hint">请选择对象类型并填写对象 ID，或从课程、资料详情进入。</p>
        ) : (
          <ObjectReport
            key={`${selected.objectType}:${selected.objectId}:${period}:${requestRevision}`}
            query={selected}
            period={period}
            requestRevision={requestRevision}
          />
        )}
      </section>
    </StatisticsLayout>
  );
}
