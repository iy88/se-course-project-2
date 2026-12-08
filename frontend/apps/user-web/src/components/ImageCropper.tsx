import { useEffect, useId, useRef, useState, type PointerEvent, type RefObject } from "react";
import "./image-cropper.css";

const outputSize = 256;
const previewSize = 360;
const inset = (previewSize - outputSize) / 2;
const minZoom = 1;
const maxZoom = 4;
const pinchSensitivity = 1.8;

type Point = { x: number; y: number };
type Crop = Point & { zoom: number };
type Props = { file: File; onConfirm: (file: File) => void; onCancel: () => void };

function draw(canvas: HTMLCanvasElement, image: HTMLImageElement, crop: Crop) {
  const scale =
    Math.max(outputSize / image.naturalWidth, outputSize / image.naturalHeight) * crop.zoom;
  const width = image.naturalWidth * scale;
  const height = image.naturalHeight * scale;
  const limitX = (width - outputSize) / 2;
  const limitY = (height - outputSize) / 2;
  crop.x = Math.max(-limitX, Math.min(limitX, crop.x));
  crop.y = Math.max(-limitY, Math.min(limitY, crop.y));
  const context = canvas.getContext("2d");
  if (!context) return;
  context.fillStyle = "#e7edf5";
  context.fillRect(0, 0, previewSize, previewSize);
  context.drawImage(
    image,
    (previewSize - width) / 2 + crop.x,
    (previewSize - height) / 2 + crop.y,
    width,
    height,
  );
}

const directions: Record<string, Point> = {
  ArrowLeft: { x: -4, y: 0 },
  ArrowRight: { x: 4, y: 0 },
  ArrowUp: { x: 0, y: -4 },
  ArrowDown: { x: 0, y: 4 },
};

function useCropPreview(
  file: File,
  encoding: RefObject<boolean>,
  setError: (message: string) => void,
) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const image = useRef<HTMLImageElement>(null);
  const crop = useRef<Crop>({ x: 0, y: 0, zoom: minZoom });
  const [ready, setReady] = useState(false);
  const [zoom, setZoom] = useState(minZoom);

  useEffect(() => {
    let active = true;
    const url = URL.createObjectURL(file);
    const loaded = new Image();
    loaded.src = url;
    void loaded.decode().then(
      () => {
        if (!active || !canvas.current) return;
        image.current = loaded;
        draw(canvas.current, loaded, crop.current);
        setReady(true);
      },
      () => {
        if (active) setError("图片无法读取，请重新选择。");
      },
    );
    return () => {
      active = false;
      URL.revokeObjectURL(url);
    };
  }, [file]);

  function redraw() {
    if (canvas.current && image.current) draw(canvas.current, image.current, crop.current);
  }

  function applyZoom(requested: number) {
    const current = crop.current;
    const next = Math.max(minZoom, Math.min(maxZoom, requested));
    const ratio = next / current.zoom;
    current.x *= ratio;
    current.y *= ratio;
    current.zoom = next;
    setZoom(next);
    redraw();
  }

  useEffect(() => {
    const target = canvas.current;
    function wheel(event: WheelEvent) {
      event.preventDefault();
      if (image.current && !encoding.current)
        applyZoom(crop.current.zoom * (event.deltaY < 0 ? 1.1 : 1 / 1.1));
    }
    target?.addEventListener("wheel", wheel, { passive: false });
    return () => target?.removeEventListener("wheel", wheel);
  }, []);

  function reset() {
    crop.current = { x: 0, y: 0, zoom: minZoom };
    setZoom(minZoom);
    redraw();
  }

  function pan(x: number, y: number) {
    crop.current.x += x;
    crop.current.y += y;
    redraw();
  }

  return { canvas, image, crop, ready, zoom, applyZoom, pan, reset };
}

type Preview = ReturnType<typeof useCropPreview>;

function useCropGestures(preview: Preview, encoding: RefObject<boolean>) {
  const pointers = useRef(new Map<number, Point>()).current;
  const pinch = useRef<{ distance: number; zoom: number } | null>(null);
  const [dragging, setDragging] = useState(false);

  const { image, crop, applyZoom, pan } = preview;

  function startPointer(event: PointerEvent<HTMLCanvasElement>) {
    if (!image.current || encoding.current || pointers.size >= 2 || event.button !== 0) return;
    pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    event.currentTarget.setPointerCapture(event.pointerId);
    if (pointers.size === 2) {
      const [first, second] = [...pointers.values()];
      pinch.current = {
        distance: Math.hypot(first.x - second.x, first.y - second.y),
        zoom: crop.current.zoom,
      };
    }
    setDragging(true);
  }

  function movePointer(event: PointerEvent<HTMLCanvasElement>) {
    const previous = pointers.get(event.pointerId);
    if (!previous || encoding.current) return;
    const point = { x: event.clientX, y: event.clientY };
    const other = [...pointers.entries()].find(([id]) => id !== event.pointerId)?.[1];
    if (other && pinch.current?.distance) {
      const distance = Math.hypot(point.x - other.x, point.y - other.y);
      applyZoom(pinch.current.zoom * (distance / pinch.current.distance) ** pinchSensitivity);
    } else if (!other) {
      const factor = previewSize / event.currentTarget.getBoundingClientRect().width;
      pan((point.x - previous.x) * factor, (point.y - previous.y) * factor);
    }
    pointers.set(event.pointerId, point);
  }

  function endPointer(event: PointerEvent<HTMLCanvasElement>) {
    pointers.delete(event.pointerId);
    if (pointers.size < 2) pinch.current = null;
    if (pointers.size === 0) setDragging(false);
  }

  return { dragging, startPointer, movePointer, endPointer };
}

function CropStage({
  preview,
  encoding,
  instructions,
}: {
  preview: Preview;
  encoding: RefObject<boolean>;
  instructions: string;
}) {
  const { canvas, image, pan } = preview;
  const { dragging, startPointer, movePointer, endPointer } = useCropGestures(preview, encoding);
  return (
    <div className={dragging ? "cropper__stage cropper__stage--dragging" : "cropper__stage"}>
      <canvas
        ref={canvas}
        width={previewSize}
        height={previewSize}
        aria-label="头像裁剪预览"
        aria-describedby={instructions}
        tabIndex={0}
        onPointerDown={startPointer}
        onPointerMove={movePointer}
        onPointerUp={endPointer}
        onPointerCancel={endPointer}
        onLostPointerCapture={endPointer}
        onKeyDown={(event) => {
          const direction = directions[event.key];
          if (!direction || !image.current || encoding.current) return;
          event.preventDefault();
          pan(direction.x, direction.y);
        }}
      />
      <div
        className="cropper__frame"
        style={{ inset: `${(inset / previewSize) * 100}%` }}
        aria-hidden="true"
      />
    </div>
  );
}

function CropZoom({ preview, busy }: { preview: Preview; busy: boolean }) {
  const slider = useId();
  const { zoom, ready, applyZoom, reset } = preview;
  return (
    <div className="cropper__zoom">
      <label htmlFor={slider}>缩放</label>
      <input
        id={slider}
        type="range"
        min={minZoom}
        max={maxZoom}
        step="0.01"
        value={zoom}
        aria-valuetext={`${Math.round(zoom * 100)}%`}
        disabled={!ready || busy}
        onChange={(event) => applyZoom(event.currentTarget.valueAsNumber)}
      />
      <output htmlFor={slider} aria-hidden="true">
        {Math.round(zoom * 100)}%
      </output>
      <button type="button" className="link-button" disabled={!ready || busy} onClick={reset}>
        重置
      </button>
    </div>
  );
}

export function ImageCropper({ file, onConfirm, onCancel }: Props) {
  const title = useId();
  const instructions = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const cancelButton = useRef<HTMLButtonElement>(null);
  const encoding = useRef(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const preview = useCropPreview(file, encoding, setError);

  useEffect(() => {
    const modal = dialog.current;
    if (!modal?.open) {
      modal?.showModal();
      cancelButton.current?.focus();
    }
  }, []);

  async function confirm() {
    const source = preview.canvas.current;
    if (!source || !preview.image.current || encoding.current) return;
    encoding.current = true;
    setBusy(true);
    setError("");
    try {
      const output = document.createElement("canvas");
      output.width = outputSize;
      output.height = outputSize;
      const context = output.getContext("2d");
      if (!context) throw new Error("Canvas context unavailable");
      context.drawImage(source, inset, inset, outputSize, outputSize, 0, 0, outputSize, outputSize);
      const blob = await new Promise<Blob | null>((resolve) =>
        output.toBlob(resolve, "image/jpeg", 0.9),
      );
      if (blob?.type !== "image/jpeg") throw new Error("JPEG encoding failed");
      const name = file.name.replace(/\.[^.]+$/, "") || "avatar";
      dialog.current?.close("confirm");
      onConfirm(new File([blob], `${name}.jpg`, { type: "image/jpeg" }));
    } catch {
      setError("无法导出裁剪后的图片，请重试。");
    } finally {
      encoding.current = false;
      setBusy(false);
    }
  }

  return (
    <dialog
      ref={dialog}
      className="cropper"
      aria-labelledby={title}
      onClose={(event) => {
        if (event.currentTarget.returnValue !== "confirm") onCancel();
      }}
      onCancel={(event) => {
        if (encoding.current) event.preventDefault();
      }}
    >
      <h2 id={title}>裁剪头像</h2>
      <p id={instructions} className="muted">
        拖动图片或按方向键移动。使用滑块、滚轮或双指捏合缩放。
      </p>
      <CropStage preview={preview} encoding={encoding} instructions={instructions} />
      <CropZoom preview={preview} busy={busy} />
      <p className="muted">虚线框内为最终头像，输出 256 × 256。</p>
      {error ? (
        <p role="alert" className="notice notice-error">
          {error}
        </p>
      ) : null}
      <div className="cropper__actions">
        <button
          ref={cancelButton}
          type="button"
          className="button button-secondary"
          disabled={busy}
          onClick={() => dialog.current?.close()}
        >
          取消
        </button>
        <button
          type="button"
          className="button"
          disabled={!preview.ready || busy}
          onClick={() => void confirm()}
        >
          {busy ? "处理中…" : "使用这张头像"}
        </button>
      </div>
    </dialog>
  );
}
