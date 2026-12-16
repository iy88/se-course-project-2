import { useId } from "react";
import type { StatisticsObjectType } from "../api";
import { statisticsObjectTypeLabels } from "../labels";
import {
  objectTypes,
  type ObjectSelectionView,
  type Selection,
} from "../statistics-object-selection";
import { ObjectSelect } from "./StatisticsObjectSelect";

export type CatalogQueryState = {
  isPending: boolean;
  isError: boolean;
  hasNextPage: boolean;
  isFetchingNextPage: boolean;
  fetchNextPage: () => unknown;
  refetch: () => unknown;
};

export type DetailQueryState = {
  isPending: boolean;
  isError: boolean;
  refetch: () => unknown;
};

export type StatisticsObjectFiltersProps = {
  type: StatisticsObjectType;
  selected: Selection | undefined;
  courseContextId: string | undefined;
  view: ObjectSelectionView;
  courses: CatalogQueryState;
  materials: CatalogQueryState;
  courseDetail: DetailQueryState;
  onTypeChange: (type: StatisticsObjectType) => void;
  onCourseChange: (value: string) => void;
  onSectionCourseChange: (value: string) => void;
  onSectionChange: (value: string) => void;
  onMaterialCourseChange: (value: string) => void;
  onMaterialChange: (value: string) => void;
  onClear: () => void;
};

function loadNextOf(query: CatalogQueryState) {
  return {
    hasNextPage: query.hasNextPage,
    isFetchingNextPage: query.isFetchingNextPage,
    onLoadNext: () => void query.fetchNextPage(),
  };
}

function CatalogErrorNotice({ message, onRetry }: { message: string; onRetry: () => void }) {
  return (
    <p className="notice notice-error">
      {message}{" "}
      <button type="button" className="link-button" onClick={onRetry}>
        重试
      </button>
    </p>
  );
}

function CourseFields({
  selected,
  view,
  courses,
  onChange,
}: {
  selected: Selection | undefined;
  view: ObjectSelectionView;
  courses: CatalogQueryState;
  onChange: (value: string) => void;
}) {
  return (
    <ObjectSelect
      label="课程"
      value={selected?.objectType === "course" ? selected.objectId : ""}
      options={view.courseSelectOptions}
      placeholder="请选择课程"
      loading={courses.isPending}
      loadingLabel="正在加载课程…"
      loadNext={loadNextOf(courses)}
      onChange={onChange}
    />
  );
}

function SectionFields({
  selected,
  courseContextId,
  view,
  courses,
  courseDetail,
  onCourseChange,
  onSectionChange,
}: {
  selected: Selection | undefined;
  courseContextId: string | undefined;
  view: ObjectSelectionView;
  courses: CatalogQueryState;
  courseDetail: DetailQueryState;
  onCourseChange: (value: string) => void;
  onSectionChange: (value: string) => void;
}) {
  return (
    <>
      <ObjectSelect
        label="课程"
        value={courseContextId ?? ""}
        options={view.contextCourseOptions}
        placeholder="请选择课程"
        loading={courses.isPending}
        loadingLabel="正在加载课程…"
        loadNext={loadNextOf(courses)}
        onChange={onCourseChange}
      />
      <ObjectSelect
        label="节"
        value={selected?.objectType === "section" ? selected.objectId : ""}
        options={view.sectionSelectOptions}
        placeholder={courseContextId === undefined ? "请先选择课程" : "请选择节"}
        loading={courseContextId !== undefined && courseDetail.isPending}
        loadingLabel="正在加载章节…"
        disabled={courseContextId === undefined || courseDetail.isError}
        onChange={onSectionChange}
      />
    </>
  );
}

function MaterialFields({
  selected,
  courseContextId,
  view,
  courses,
  materials,
  courseDetail,
  onCourseChange,
  onMaterialChange,
}: {
  selected: Selection | undefined;
  courseContextId: string | undefined;
  view: ObjectSelectionView;
  courses: CatalogQueryState;
  materials: CatalogQueryState;
  courseDetail: DetailQueryState;
  onCourseChange: (value: string) => void;
  onMaterialChange: (value: string) => void;
}) {
  const loadingMaterials =
    materials.isPending || (courseContextId !== undefined && courseDetail.isPending);
  return (
    <>
      <ObjectSelect
        label="课程（可选）"
        value={courseContextId ?? ""}
        options={view.contextCourseOptions}
        placeholder="全部课程"
        loading={courses.isPending}
        loadingLabel="正在加载课程…"
        loadNext={loadNextOf(courses)}
        onChange={onCourseChange}
      />
      <ObjectSelect
        label="资料"
        value={selected?.objectType === "material" ? selected.objectId : ""}
        options={view.materialSelectOptions}
        placeholder="请选择资料"
        loading={loadingMaterials}
        loadingLabel="正在加载资料…"
        loadNext={loadNextOf(materials)}
        onChange={onMaterialChange}
      />
    </>
  );
}

function ObjectTypeFields(props: StatisticsObjectFiltersProps) {
  if (props.type === "course") {
    return (
      <CourseFields
        selected={props.selected}
        view={props.view}
        courses={props.courses}
        onChange={props.onCourseChange}
      />
    );
  }
  if (props.type === "section") {
    return (
      <SectionFields
        selected={props.selected}
        courseContextId={props.courseContextId}
        view={props.view}
        courses={props.courses}
        courseDetail={props.courseDetail}
        onCourseChange={props.onSectionCourseChange}
        onSectionChange={props.onSectionChange}
      />
    );
  }
  return (
    <MaterialFields
      selected={props.selected}
      courseContextId={props.courseContextId}
      view={props.view}
      courses={props.courses}
      materials={props.materials}
      courseDetail={props.courseDetail}
      onCourseChange={props.onMaterialCourseChange}
      onMaterialChange={props.onMaterialChange}
    />
  );
}

function CatalogNotices({
  type,
  courseContextId,
  courses,
  materials,
  courseDetail,
}: Pick<
  StatisticsObjectFiltersProps,
  "type" | "courseContextId" | "courses" | "materials" | "courseDetail"
>) {
  return (
    <>
      {courses.isError ? (
        <CatalogErrorNotice message="课程列表加载失败。" onRetry={() => void courses.refetch()} />
      ) : null}
      {type === "material" && materials.isError ? (
        <CatalogErrorNotice message="资料目录加载失败。" onRetry={() => void materials.refetch()} />
      ) : null}
      {(type === "section" || type === "material") &&
      courseContextId !== undefined &&
      courseDetail.isError ? (
        <CatalogErrorNotice
          message="课程详情加载失败。"
          onRetry={() => void courseDetail.refetch()}
        />
      ) : null}
    </>
  );
}

export function StatisticsObjectFilters(props: StatisticsObjectFiltersProps) {
  const typeId = useId();
  return (
    <>
      <div className="filters">
        <div className="field">
          <label htmlFor={typeId}>对象类型</label>
          <select
            id={typeId}
            value={props.type}
            onChange={(event) =>
              props.onTypeChange(event.currentTarget.value as StatisticsObjectType)
            }
          >
            {objectTypes.map((value) => (
              <option key={value} value={value}>
                {statisticsObjectTypeLabels[value]}
              </option>
            ))}
          </select>
        </div>
        <ObjectTypeFields {...props} />
        {props.selected === undefined ? null : (
          <button type="button" className="button" onClick={props.onClear}>
            清除
          </button>
        )}
      </div>
      <CatalogNotices
        type={props.type}
        courseContextId={props.courseContextId}
        courses={props.courses}
        materials={props.materials}
        courseDetail={props.courseDetail}
      />
    </>
  );
}
