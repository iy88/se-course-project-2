import { useRef, useState } from "react";
import { ApiError, type ConfirmedDraftMaterial } from "@project2/api-client";
import {
  newMaterialUploadItem,
  uploadMaterialItem,
  type MaterialUploadItem,
} from "./material-upload";

function describeError(error: unknown): string {
  if (error instanceof ApiError) return error.message;
  if (error instanceof Error && error.message !== "") return error.message;
  return "操作未完成，请重试。";
}

/** Per-item upload state for the material picker; each file owns its own request and retry. */
export function useMaterialUpload(onInsert: (file: ConfirmedDraftMaterial) => void) {
  const [items, setItems] = useState<MaterialUploadItem[]>([]);
  const itemsRef = useRef<MaterialUploadItem[]>([]);
  const insertedRef = useRef(new Set<string>());

  function put(next: MaterialUploadItem[]) {
    itemsRef.current = next;
    setItems(next);
  }

  function patch(id: string, changes: Partial<MaterialUploadItem>) {
    put(itemsRef.current.map((item) => (item.id === id ? { ...item, ...changes } : item)));
  }

  async function upload(id: string) {
    const item = itemsRef.current.find((candidate) => candidate.id === id);
    if (!item || item.inserted) return;
    try {
      const confirmed = await uploadMaterialItem(item, (changes) => patch(id, changes));
      patch(id, { stage: "ready", inserted: true });
      if (!insertedRef.current.has(id)) {
        insertedRef.current.add(id);
        onInsert(confirmed);
      }
    } catch (error) {
      patch(id, { stage: "failed", error: describeError(error) });
    }
  }

  async function start(files: File[]) {
    const next = files.map(newMaterialUploadItem);
    put(next);
    await Promise.all(next.map((item) => upload(item.id)));
  }

  return { items, start, retry: (id: string) => void upload(id) };
}
