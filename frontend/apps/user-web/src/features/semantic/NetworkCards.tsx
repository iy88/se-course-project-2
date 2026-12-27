import type { Core } from "cytoscape";
import type { CSSProperties, RefObject } from "react";
import type { NetworkNode } from "./use-category-colors";
import { CARD, SECTION } from "./routing";
import "./network-cards.css";

const icons = [
  [
    /视觉|图像|摄影|成像|光学/u,
    "M3 8V5a2 2 0 0 1 2-2h3m8 0h3a2 2 0 0 1 2 2v3m0 8v3a2 2 0 0 1-2 2h-3M8 21H5a2 2 0 0 1-2-2v-3M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0M12 11.5v1",
  ],
  [
    /机器学习|人工智能|神经|深度学习|网络|图论/u,
    "M9 6l6 4m0 4-6 4M6 8v8M9 5a3 3 0 1 1-6 0 3 3 0 1 1 6 0M21 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0M9 19a3 3 0 1 1-6 0 3 3 0 1 1 6 0",
  ],
  [/随机|信号|波动|音频/u, "M2 9c6 0 5 10 10 10s4-10 10-10M2 15c6 0 5-10 10-10s4 10 10 10"],
  [
    /概率|数学|微积|统计|代数|几何/u,
    "M3 7c1-2 2-2 5-2h13M9 5c0 4 0 11-3 15m10-15-1 11c0 4 4 4 5 2",
  ],
  [
    /企业级|服务端|数据库|分布式|云计算/u,
    "M4 3h16a1 1 0 0 1 1 1v6H3V4a1 1 0 0 1 1-1Zm-1 11h18v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1ZM6 6.5h.1M6 17.5h.1M11 6.5h6m-6 11h6",
  ],
  [/程序|编程|算法|代码|开发/u, "M7 6 1.5 12 7 18m10-12 5.5 6-5.5 6M14 3l-4 18"],
  [/工程|架构|设计|系统/u, "M12 3 2 8l10 5 10-5ZM2 12l10 5 10-5m-20 4 10 5 10-5"],
] as const;
const defaultIcon = "M2 9 12 4l10 5-10 5ZM6 11v6q6 5 12 0v-6M22 9v7";

export function cardSize(node: NetworkNode) {
  if (node.nodeType === "SECTION") return SECTION;
  const units = Array.from(node.title).reduce((n, char) => n + (/[ -~]/u.test(char) ? 0.57 : 1), 0);
  const width = Math.min(CARD.width, Math.max(173, Math.ceil(84 + 16.5 * units)));
  return { width, height: CARD.height };
}

type Props = { nodes: NetworkNode[]; layer: RefObject<HTMLDivElement | null> };

export function NetworkCards({ nodes, layer }: Props) {
  return (
    <div ref={layer} className="semantic-card-layer" aria-hidden="true">
      {nodes.map((node) => {
        const course = node.nodeType === "COURSE";
        const style = {
          ...cardSize(node),
          "--accent": node.stroke,
          "--tint": node.fill,
        } as CSSProperties;
        return (
          <div
            key={node.nodeKey}
            data-key={node.nodeKey}
            style={style}
            className={course ? "graph-card graph-course" : "graph-card graph-section"}
          >
            {course && (
              <span>
                <svg
                  viewBox="0 0 24 24"
                  stroke="currentColor"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                  fill="none"
                  strokeWidth="1.75"
                >
                  <path d={icons.find(([re]) => re.test(node.title))?.[1] ?? defaultIcon} />
                </svg>
              </span>
            )}
            <div>
              <strong>{node.title}</strong>
              {course && <small>{node.category?.name ?? "未分类"}</small>}
            </div>
          </div>
        );
      })}
    </div>
  );
}

// Cytoscape owns hit testing, dragging and zoom. Its render event aligns the HTML labels in the same frame.
export function renderCards(graph: Core, layer: HTMLDivElement) {
  const zoom = graph.zoom();
  for (const child of layer.children) {
    const card = child as HTMLElement;
    const node = graph.getElementById(card.dataset.key!);
    if (node.empty()) continue;
    const { x, y } = node.renderedPosition();
    card.style.transform = `translate(${x}px, ${y}px) translate(-50%, -50%) scale(${zoom})`;
    card.classList.toggle("is-chosen", node.hasClass("chosen"));
    card.classList.toggle("is-hovered", node.hasClass("hovered"));
    card.classList.toggle("is-faded", node.hasClass("faded"));
  }
}
