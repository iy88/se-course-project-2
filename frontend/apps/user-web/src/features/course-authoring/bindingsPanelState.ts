import { useState } from "react";
import {
  courseAuthoringApi,
  type CourseDraftBindingsUpdate,
  type CourseDraftView,
  type PickerMaterialRow,
} from "./api";
import { courseErrorMessage, isDraftConflict } from "./messages";

type Binding = CourseDraftView["bindings"][number];

export function bindingInputs(draft: CourseDraftView): CourseDraftBindingsUpdate["bindings"] {
  return draft.bindings.map((binding) =>
    binding.targetType === "COURSE"
      ? { targetType: "COURSE", materialId: binding.materialId }
      : {
          targetType: "SECTION",
          targetId: binding.targetId ?? "",
          materialId: binding.materialId,
        },
  );
}

function parseTarget(target: string): Pick<Binding, "targetType" | "targetId"> {
  if (!target.startsWith("SECTION:")) {
    return { targetType: "COURSE", targetId: null };
  }
  return { targetType: "SECTION", targetId: target.slice("SECTION:".length) };
}

type BindingsInput = {
  courseId: string;
  draft: CourseDraftView;
  revision: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
};

export function useBindingsPanelActions(
  { courseId, draft, revision, onSaved, onRefresh }: BindingsInput,
  target: string,
) {
  const [busyId, setBusyId] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [status, setStatus] = useState("");

  async function commit(
    bindings: CourseDraftBindingsUpdate["bindings"],
    busyKey: string,
    successMessage: string,
  ) {
    setBusyId(busyKey);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const result = await courseAuthoringApi.saveDraftBindings(courseId, {
        draftRevision: revision,
        bindings,
      });
      onSaved(result.draftRevision);
      setStatus(successMessage);
      await onRefresh();
    } catch (failure) {
      if (isDraftConflict(failure)) {
        setConflict(true);
        await onRefresh();
      } else {
        setError(courseErrorMessage(failure));
      }
    } finally {
      setBusyId(null);
    }
  }

  async function removeBinding(bindingId: string) {
    if (busyId) return;
    const remaining = draft.bindings.filter((binding) => binding.bindingId !== bindingId);
    await commit(bindingInputs({ ...draft, bindings: remaining }), bindingId, "绑定已更新。");
  }

  async function addBinding(material: PickerMaterialRow) {
    if (busyId) return;
    const scope = parseTarget(target);
    const duplicate = draft.bindings.some(
      (binding) =>
        binding.targetType === scope.targetType &&
        binding.targetId === scope.targetId &&
        binding.materialId === material.materialId,
    );
    if (duplicate) {
      setError("该资料已绑定到所选范围。");
      return;
    }
    const added: CourseDraftBindingsUpdate["bindings"][number] =
      scope.targetType === "COURSE"
        ? { targetType: "COURSE", materialId: material.materialId }
        : {
            targetType: "SECTION",
            targetId: scope.targetId ?? "",
            materialId: material.materialId,
          };
    await commit([...bindingInputs(draft), added], "add", `已绑定资料：${material.fileName}。`);
  }

  return { busyId, error, conflict, status, removeBinding, addBinding };
}
