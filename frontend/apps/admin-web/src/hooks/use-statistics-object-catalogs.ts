import { useEffect, useMemo } from "react";
import type { MaterialManagement, StatisticsObjectType } from "../api";
import type { Selection } from "../statistics-object-selection";
import {
  useCourseCatalog,
  useCourseDetail,
  useMaterialCatalog,
  useMaterialDetail,
  useSectionCourseLookup,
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
  setCourseContextId: (courseId: string) => void,
) {
  const courses = useCourseCatalog();
  const courseIds = useMemo(() => courses.items.map((course) => course.courseId), [courses.items]);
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
  const sectionLookup = useSectionCourseLookup(
    selected?.objectType === "section" ? selected.objectId : undefined,
    courseContextId,
    courseIds,
  );
  useEffect(() => {
    if (courseContextId === undefined && sectionLookup.data !== undefined) {
      setCourseContextId(sectionLookup.data.courseId);
    }
  }, [courseContextId, sectionLookup.data, setCourseContextId]);
  const displayedCourseDetail =
    courseDetail.data ??
    (sectionLookup.data !== undefined && sectionLookup.data.courseId === courseContextId
      ? sectionLookup.data
      : undefined);
  return { courses, courseDetail, displayedCourseDetail };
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
  setCourseContextId: (courseId: string) => void,
) {
  const courseCatalog = useStatisticsCourseCatalog(
    type,
    selected,
    courseContextId,
    setCourseContextId,
  );
  const materialCatalog = useStatisticsMaterialCatalog(type, selected);
  return { ...courseCatalog, ...materialCatalog };
}
