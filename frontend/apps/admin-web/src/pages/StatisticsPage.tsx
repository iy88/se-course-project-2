import { StatisticsFilterForm } from "../components/StatisticsFilterForm";
import { StatisticsSection } from "../components/StatisticsSection";
import { useStatisticsFilters } from "../hooks/use-admin-statistics";

/**
 * ST-05 management view. The filters describe one read, and the report below is always the result
 * of the applied filters rather than of what is currently typed into the form.
 */
export function StatisticsPage() {
  const filters = useStatisticsFilters();

  return (
    <div className="page-stack">
      <section className="panel">
        <div className="panel-heading">
          <h2>统计</h2>
        </div>
        <p className="panel-hint">
          按周期汇总反馈、学习与模型用量。选择课程、节或资料后，可另看该对象的学生数与周期访问量。
        </p>
        <StatisticsFilterForm
          applied={filters.applied}
          formVersion={filters.formVersion}
          error={filters.filterError}
          onSubmit={filters.apply}
          onClear={filters.clear}
          onRefresh={filters.refresh}
        />
      </section>
      <StatisticsSection filters={filters.applied} requestRevision={filters.requestRevision} />
    </div>
  );
}
