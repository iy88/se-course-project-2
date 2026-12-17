import type { MaterialManagement, StatisticsObjectType } from "../api";
import type { Selection } from "../statistics-object-selection";
import {
  useCourseCatalog,
  useCourseDetail,
  useMaterialCatalog,
  useMaterialDetail,
} from "./use-admin-statistics";

function materialDetailNameOf(
  detail: MaterialManagement | undefined,
  selected: Selection | undefined,
): string | undefined {
  if (detail === undefined || selected === undefined) return undefined;
  return detail.materialId === selected.objectId ? detail.name : undefined;
}

function useStatisticsCourseCatalog(
  type: StatisticsObjectType,
  selected: Selection | undefined,
  courseContextId: string | undefined,
) {
  const courses = useCourseCatalog();
  const selectedCourseInCatalog =
    selected?.objectType === "course" &&
    courses.items.some((course) => course.courseId === selected.objectId);
  const detailCourseId =
    type === "course"
      ? selected !== undefined && !courses.isPending && !selectedCourseInCatalog
        ? selected.objectId
        : undefined
      : courseContextId;
  const courseDetail = useCourseDetail(detailCourseId);
  return { courses, courseDetail, displayedCourseDetail: courseDetail.data };
}

function useStatisticsMaterialCatalog(type: StatisticsObjectType, selected: Selection | undefined) {
  const materials = useMaterialCatalog(type === "material");
  const selectedMaterialInCatalog =
    selected?.objectType === "material" &&
    materials.items.some((material) => material.materialId === selected.objectId);
  const materialDetailId =
    selected?.objectType === "material" && !materials.isPending && !selectedMaterialInCatalog
      ? selected.objectId
      : undefined;
  const materialDetail = useMaterialDetail(materialDetailId);
  return {
    materials,
    materialDetailName: materialDetailNameOf(materialDetail.data, selected),
  };
}

export function useStatisticsObjectCatalogs(
  type: StatisticsObjectType,
  selected: Selection | undefined,
  courseContextId: string | undefined,
) {
  const courseCatalog = useStatisticsCourseCatalog(type, selected, courseContextId);
  const materialCatalog = useStatisticsMaterialCatalog(type, selected);
  return { ...courseCatalog, ...materialCatalog };
}
