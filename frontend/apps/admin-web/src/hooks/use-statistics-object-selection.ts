import { useState } from "react";
import type { StatisticsObjectType } from "../api";
import { objectStatisticsHref } from "../statistics-object-link";
import { initialLocation, type Selection } from "../statistics-object-selection";

export function useStatisticsObjectSelection() {
  const [query] = useState(initialLocation);
  const [type, setType] = useState<StatisticsObjectType>(
    query.type ?? query.selection?.objectType ?? "course",
  );
  const [selected, setSelected] = useState<Selection | undefined>(query.selection);
  const [courseContextId, setCourseContextId] = useState<string | undefined>(query.courseId);

  const syncLocation = (next: Selection | undefined, nextCourseId = courseContextId) => {
    let href = "/statistics/objects";
    if (next !== undefined) {
      if (next.objectType === "course") {
        href = objectStatisticsHref({ objectType: "course", objectId: next.objectId });
      } else if (next.objectType === "section") {
        if (nextCourseId !== undefined) {
          href = objectStatisticsHref({
            objectType: "section",
            objectId: next.objectId,
            courseId: nextCourseId,
          });
        }
      } else {
        href = objectStatisticsHref({
          objectType: "material",
          objectId: next.objectId,
          ...(nextCourseId === undefined ? {} : { courseId: nextCourseId }),
        });
      }
    }
    window.history.replaceState(window.history.state, "", href);
  };

  const chooseObject = (objectType: StatisticsObjectType, objectId: string) => {
    if (objectId === "") {
      setSelected(undefined);
      syncLocation(undefined);
      return;
    }
    const next = { objectType, objectId };
    setSelected(next);
    syncLocation(next);
  };

  const changeType = (nextType: StatisticsObjectType) => {
    const nextCourseId =
      nextType !== "course" && selected?.objectType === "course"
        ? selected.objectId
        : courseContextId;
    setType(nextType);
    if (nextType !== "course" && selected?.objectType === "course") {
      setCourseContextId(selected.objectId);
    }
    if (selected !== undefined && selected.objectType !== nextType) {
      setSelected(undefined);
      syncLocation(undefined, nextCourseId);
    }
  };

  const changeSectionCourse = (value: string) => {
    const nextCourseId = value === "" ? undefined : value;
    setCourseContextId(nextCourseId);
    setSelected(undefined);
    syncLocation(undefined, nextCourseId);
  };

  const changeMaterialCourse = (value: string) => {
    const nextCourseId = value === "" ? undefined : value;
    setCourseContextId(nextCourseId);
    syncLocation(selected, nextCourseId);
  };

  const clear = () => {
    setSelected(undefined);
    setCourseContextId(undefined);
    syncLocation(undefined, undefined);
  };

  return {
    type,
    selected,
    courseContextId,
    changeType,
    chooseObject,
    changeSectionCourse,
    changeMaterialCourse,
    clear,
  };
}
