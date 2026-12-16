import { useMemo, useState } from "react";
import type { StatisticsPeriod } from "../api";
import { StatisticsLayout } from "../components/StatisticsLayout";
import { StatisticsObjectFilters } from "../components/StatisticsObjectFilters";
import { StatisticsObjectReport } from "../components/StatisticsObjectReport";
import { StatisticsPeriodPicker } from "../components/StatisticsPeriodPicker";
import { useStatisticsObjectCatalogs } from "../hooks/use-statistics-object-catalogs";
import { useStatisticsObjectSelection } from "../hooks/use-statistics-object-selection";
import { buildObjectSelectionView } from "../statistics-object-selection";

/**
 * Object reach selected from the real course, section and material catalogs. A detail entry may
 * link with `objectType`, `objectId` and for a section its `courseId`; the matching option is
 * selected automatically and its name is read from the catalog or detail projection. There is no
 * manual identifier input.
 */
export function StatisticsObjectsPage() {
  const selection = useStatisticsObjectSelection();
  const [period, setPeriod] = useState<StatisticsPeriod>("7d");
  const [requestRevision, setRequestRevision] = useState(0);
  const catalogs = useStatisticsObjectCatalogs(
    selection.type,
    selection.selected,
    selection.courseContextId,
    selection.setCourseContextId,
  );
  const view = useMemo(
    () =>
      buildObjectSelectionView({
        selected: selection.selected,
        courseContextId: selection.courseContextId,
        courseItems: catalogs.courses.items,
        materialItems: catalogs.materials.items,
        displayedCourseDetail: catalogs.displayedCourseDetail,
        materialDetailName: catalogs.materialDetailName,
      }),
    [
      selection.selected,
      selection.courseContextId,
      catalogs.courses.items,
      catalogs.materials.items,
      catalogs.displayedCourseDetail,
      catalogs.materialDetailName,
    ],
  );
  const { chooseObject } = selection;
  const selected = selection.selected;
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
        <StatisticsObjectFilters
          type={selection.type}
          selected={selected}
          courseContextId={selection.courseContextId}
          view={view}
          courses={catalogs.courses}
          materials={catalogs.materials}
          courseDetail={catalogs.courseDetail}
          onTypeChange={selection.changeType}
          onCourseChange={(value) => chooseObject("course", value)}
          onSectionCourseChange={selection.changeSectionCourse}
          onSectionChange={(value) => chooseObject("section", value)}
          onMaterialCourseChange={selection.changeMaterialCourse}
          onMaterialChange={(value) => chooseObject("material", value)}
          onClear={selection.clear}
        />
        {selected === undefined ? (
          <p className="panel-hint">请选择课程、节或资料，或从课程、节、资料详情进入。</p>
        ) : (
          <StatisticsObjectReport
            key={
              selected.objectType + ":" + selected.objectId + ":" + period + ":" + requestRevision
            }
            query={selected}
            period={period}
            requestRevision={requestRevision}
            objectName={view.selectedName}
          />
        )}
      </section>
    </StatisticsLayout>
  );
}
