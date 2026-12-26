import { lazy, Suspense, useId, useRef, useState } from "react";
import type { SemanticEdge } from "./api";
import type { NetworkNode } from "./use-category-colors";
import { NetworkBoundary } from "./NetworkBoundary";

type Props = {
  node: NetworkNode;
  nodes: Map<string, NetworkNode>;
  related: SemanticEdge[];
  onPick: (key: string) => void;
};

// A separate canvas keeps the full network's pan, zoom and hand-placed cards intact.
export function DirectRelations({ node, nodes, related, onPick }: Props) {
  const [Canvas] = useState(() => lazy(() => import("./NetworkCanvas")));
  const [open, setOpen] = useState(false);
  const dialog = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const keys = new Set(related.flatMap(({ source, target }) => [source, target]));
  const visible = [...nodes.values()].filter((n) => keys.has(n.nodeKey));
  const close = () => dialog.current?.close();
  function inspect(key: string) {
    close();
    onPick(key);
  }
  return (
    <>
      <button
        className="semantic-focus-trigger"
        type="button"
        aria-haspopup="dialog"
        onClick={() => {
          dialog.current?.showModal();
          setOpen(true);
        }}
      >
        <svg
          width="16"
          height="16"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.8"
          aria-hidden="true"
        >
          <path d="M8 3H4a1 1 0 0 0-1 1v4m13-5h4a1 1 0 0 1 1 1v4M3 16v4a1 1 0 0 0 1 1h4m8 0h4a1 1 0 0 0 1-1v-4" />
          <circle cx="12" cy="12" r="4" />
        </svg>
        只看直接关联
      </button>
      <dialog
        className="semantic-direct"
        ref={dialog}
        aria-labelledby={titleId}
        onKeyDown={(e) => e.stopPropagation()}
        onClose={() => setOpen(false)}
      >
        <header>
          <div>
            <p>直接关联 · {visible.length - 1} 个相邻节点</p>
            <h2 id={titleId}>{node.title}</h2>
          </div>
          <button type="button" className="button button-secondary button-sm" onClick={close}>
            返回全图
          </button>
        </header>
        {open && (
          <NetworkBoundary label="直接关联" className="semantic-stage-state">
            <div className="semantic-stage">
              <Suspense fallback={<div className="semantic-stage-state">正在绘制直接关联…</div>}>
                <Canvas
                  nodes={visible}
                  edges={related}
                  selected={node.nodeKey}
                  focusNode={null}
                  onSelect={inspect}
                  onOpen={inspect}
                  onDismiss={close}
                />
              </Suspense>
            </div>
          </NetworkBoundary>
        )}
      </dialog>
    </>
  );
}
