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

  function put(next: PanelUploadItem[]) {
    itemsRef.current = next;
    setItems(next);
  }

  function patch(id: string, changes: Partial<PanelUploadItem>) {
    put(itemsRef.current.map((item) => (item.id === id ? { ...item, ...changes } : item)));
  }

  async function upload(id: string, context: UploadContext) {
    const item = itemsRef.current.find((candidate) => candidate.id === id);
    if (!item) return;
    try {
      await runUpload(item, context, patch);
      await client.invalidateQueries({ queryKey: materialKeys.all });
    } catch (error) {
      patch(id, { stage: "failed", error: describe(error) });
    }
  }

  function select(files: File[], context: UploadContext, baseName: string) {
    put(files.map((file) => newUploadItem(file, context.mode === "new" ? baseName : "")));
  }

  async function start(context: UploadContext) {
    const queued = itemsRef.current.filter((item) => item.stage === "queued");
    if (queued.length === 0) return;
    setRunning(true);
    // Every item owns its own request, so one failure never cancels the remaining files.
    await Promise.all(queued.map((item) => upload(item.id, context)));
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

  return { items, running, select, start, retry: upload, submit };
}
