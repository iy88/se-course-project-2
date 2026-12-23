import { useEffect, useEffectEvent, type RefObject } from "react";

/** Scope drops to the containing composer, including its textarea and preview. */
export function useAttachmentDrop(
  input: RefObject<HTMLInputElement | null>,
  addFiles: (files: File[]) => void,
) {
  const onFiles = useEffectEvent(addFiles);
  useEffect(() => {
    const picker = input.current;
    const form = picker?.form;
    if (!picker || !form) return;

    const over = (event: DragEvent) => {
      const data = event.dataTransfer;
      if (!data?.types.includes("Files")) return;
      event.preventDefault();
      data.dropEffect = picker.disabled ? "none" : "copy";
      form.classList.toggle("is-dropping", !picker.disabled);
    };

    const leave = (event: DragEvent) => {
      if (event.relatedTarget instanceof Node && form.contains(event.relatedTarget)) return;
      form.classList.remove("is-dropping");
    };

    const drop = (event: DragEvent) => {
      form.classList.remove("is-dropping");
      const data = event.dataTransfer;
      if (!data?.types.includes("Files")) return;
      event.preventDefault();
      if (!picker.disabled) onFiles(Array.from(data.files));
    };

    form.addEventListener("dragenter", over);
    form.addEventListener("dragover", over);
    form.addEventListener("dragleave", leave);
    form.addEventListener("drop", drop);
    return () => {
      form.classList.remove("is-dropping");
      form.removeEventListener("dragenter", over);
      form.removeEventListener("dragover", over);
      form.removeEventListener("dragleave", leave);
      form.removeEventListener("drop", drop);
    };
  }, [input]);
}
