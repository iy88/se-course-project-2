import { isUuid, type CourseDetail, type StatisticsObjectType } from "./api";

export const objectTypes: readonly StatisticsObjectType[] = ["course", "section", "material"];

export type Selection = { objectType: StatisticsObjectType; objectId: string };

export type InitialLocation = {
  type?: StatisticsObjectType;
  selection?: Selection;
  courseId?: string;
};

export type SelectOption = { value: string; label: string };

export type CatalogCourse = { courseId: string; name: string };

export type CatalogMaterial = { materialId: string; name: string };

export function initialLocation(): InitialLocation {
  const search = new URLSearchParams(window.location.search);
  const rawType = search.get("objectType");
  const type =
    rawType !== null && (objectTypes as readonly string[]).includes(rawType)
      ? (rawType as StatisticsObjectType)
      : undefined;
  const objectId = search.get("objectId") ?? "";
  const rawCourseId = search.get("courseId") ?? "";
  const courseId = isUuid(rawCourseId) ? rawCourseId : undefined;
  const selection =
    type !== undefined && isUuid(objectId) && (type !== "section" || courseId !== undefined)
      ? { objectType: type, objectId }
      : undefined;
  return {
    ...(type === undefined ? {} : { type }),
    ...(selection === undefined ? {} : { selection }),
    ...(courseId === undefined ? {} : { courseId }),
  };
}

export function withSelectedOption(
  options: SelectOption[],
  selectedValue: string,
  selectedLabel: string | undefined,
  fallbackLabel: string,
): SelectOption[] {
  if (selectedValue === "" || options.some((option) => option.value === selectedValue)) {
    return options;
  }
  return [...options, { value: selectedValue, label: selectedLabel ?? fallbackLabel }];
}

export function sectionOptionsOf(detail: CourseDetail | undefined): SelectOption[] {
  if (!detail) return [];
  return detail.chapters.flatMap((chapter) =>
    chapter.sections.map((section) => ({
      value: section.sectionId,
      label: section.title,
    })),
  );
}

export function sectionNameOf(
  detail: CourseDetail | undefined,
  sectionId: string,
): string | undefined {
  if (!detail) return undefined;
  for (const chapter of detail.chapters) {
    const section = chapter.sections.find((entry) => entry.sectionId === sectionId);
    if (section) return section.title;
  }
  return undefined;
}

function courseOptionsOf(courses: readonly CatalogCourse[]): SelectOption[] {
  return courses.map((course) => ({ value: course.courseId, label: course.name }));
}

function materialOptionsOf(
  catalog: readonly CatalogMaterial[],
  courseDetail: CourseDetail | undefined,
): SelectOption[] {
  const names = new Map<string, string>();
  for (const item of catalog) names.set(item.materialId, item.name);
  for (const item of courseDetail?.materials ?? []) {
    if (!names.has(item.materialId)) names.set(item.materialId, item.materialName);
  }
  return [...names.entries()].map(([value, label]) => ({ value, label }));
}

function courseDetailName(
  courseId: string | undefined,
  displayedCourseDetail: CourseDetail | undefined,
  courseOptions: readonly SelectOption[],
): string | undefined {
  if (courseId === undefined) return undefined;
  if (displayedCourseDetail !== undefined && displayedCourseDetail.courseId === courseId) {
    return displayedCourseDetail.name;
  }
  return courseOptions.find((option) => option.value === courseId)?.label;
}

type SelectionNameSources = {
  selected: Selection | undefined;
  courseOptions: readonly SelectOption[];
  displayedCourseDetail: CourseDetail | undefined;
  materialOptions: readonly SelectOption[];
  materialDetailName: string | undefined;
};

function selectionNameOf({
  selected,
  courseOptions,
  displayedCourseDetail,
  materialOptions,
  materialDetailName,
}: SelectionNameSources): string | undefined {
  if (selected === undefined) return undefined;
  if (selected.objectType === "course") {
    return (
      courseOptions.find((option) => option.value === selected.objectId)?.label ??
      courseDetailName(selected.objectId, displayedCourseDetail, courseOptions)
    );
  }
  if (selected.objectType === "section") {
    return sectionNameOf(displayedCourseDetail, selected.objectId);
  }
  return (
    materialOptions.find((option) => option.value === selected.objectId)?.label ??
    materialDetailName
  );
}

export type ObjectSelectionViewSources = {
  selected: Selection | undefined;
  courseContextId: string | undefined;
  courseItems: readonly CatalogCourse[];
  materialItems: readonly CatalogMaterial[];
  displayedCourseDetail: CourseDetail | undefined;
  materialDetailName: string | undefined;
};

export type ObjectSelectionView = {
  selectedName: string | undefined;
  courseSelectOptions: SelectOption[];
  contextCourseOptions: SelectOption[];
  sectionSelectOptions: SelectOption[];
  materialSelectOptions: SelectOption[];
};

export function buildObjectSelectionView(sources: ObjectSelectionViewSources): ObjectSelectionView {
  const courseOptions = courseOptionsOf(sources.courseItems);
  const sectionOptions = sectionOptionsOf(sources.displayedCourseDetail);
  const materialOptions = materialOptionsOf(sources.materialItems, sources.displayedCourseDetail);
  const selectedName = selectionNameOf({
    selected: sources.selected,
    courseOptions,
    displayedCourseDetail: sources.displayedCourseDetail,
    materialOptions,
    materialDetailName: sources.materialDetailName,
  });
  const contextName = courseDetailName(
    sources.courseContextId,
    sources.displayedCourseDetail,
    courseOptions,
  );
  return {
    selectedName,
    courseSelectOptions: withSelectedOption(
      courseOptions,
      sources.selected?.objectType === "course" ? sources.selected.objectId : "",
      selectedName,
      "已选课程",
    ),
    contextCourseOptions: withSelectedOption(
      courseOptions,
      sources.courseContextId ?? "",
      contextName,
      "已选课程",
    ),
    sectionSelectOptions: withSelectedOption(
      sectionOptions,
      sources.selected?.objectType === "section" ? sources.selected.objectId : "",
      selectedName,
      "已选节",
    ),
    materialSelectOptions: withSelectedOption(
      materialOptions,
      sources.selected?.objectType === "material" ? sources.selected.objectId : "",
      selectedName,
      "已选资料",
    ),
  };
}
