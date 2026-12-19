import { useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { toast } from "@project2/ui/notifications";
import { api } from "../../api";
import { materialKeys } from "../../hooks/use-materials";
import { describe } from "./material-action";
import {
  newUploadItem,
  runUpload,
  type PanelUploadItem,
  type UploadContext,
} from "./material-upload-flow";

/** Queue state and per-item requests for the admin upload panel. */
export function useUploadPanel() {
  const client = useQueryClient();
  const [items, setItems] = useState<PanelUploadItem[]>([]);
  const [running, setRunning] = useState(false);
  const itemsRef = useRef<PanelUploadItem[]>([]);
  const filesRef = useRef<File[]>([]);

  function put(next: PanelUploadItem[]) {
    itemsRef.current = next;
    setItems(next);
  }

  function patch(id: string, changes: Partial<PanelUploadItem>) {
    put(itemsRef.current.map((item) => (item.id === id ? { ...item, ...changes } : item)));
  }

  function select(files: File[]) {
    filesRef.current = files;
    put(files.map((file) => newUploadItem(file, "")));
  }

  function clear() {
    filesRef.current = [];
    put([]);
  }

  async function upload(id: string) {
    const item = itemsRef.current.find((candidate) => candidate.id === id);
    if (!item?.uploadContext) return;
    try {
      await runUpload(item, item.uploadContext, patch);
      await client.invalidateQueries({ queryKey: materialKeys.all });
    } catch (error) {
      patch(id, { stage: "failed", error: describe(error) });
    }
  }

  async function start(context: UploadContext, baseName: string) {
    const files = filesRef.current;
    if (files.length === 0) return;
    if (context.mode === "version" && files.length > 1) return;
    const pinned = { ...context };
    const next = files.map((file) => ({
      ...newUploadItem(file, context.mode === "new" ? baseName : ""),
      uploadContext: pinned,
    }));
    put(next);
    setRunning(true);
    // Every item owns its own request, so one failure never cancels the remaining files.
    await Promise.all(next.map((item) => upload(item.id)));
    setRunning(false);
    const failed = itemsRef.current.filter((item) => item.stage === "failed").length;
    toast.info(
      failed === 0 ? "所选文件已确认，可逐个送审。" : `已完成，${failed} 个文件需要重试。`,
    );
  }

  async function submit(id: string) {
    const item = itemsRef.current.find((candidate) => candidate.id === id);
    if (!item?.versionId) return;
    patch(id, { stage: "submitting" });
    try {
      await api.materials.submitMaterialVersion(item.versionId, undefined, crypto.randomUUID());
      patch(id, { stage: "submitted" });
      await client.invalidateQueries({ queryKey: materialKeys.all });
    } catch (error) {
      patch(id, { stage: "failed", error: describe(error) });
    }
  }

  return { items, running, select, clear, start, retry: upload, submit };
}
