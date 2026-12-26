import type { NetworkNode } from "./use-category-colors";
import cytoscape, { type Core, type EventObject } from "cytoscape";
import { useEffect, useRef, useState, type RefObject } from "react";
import type { SemanticEdge } from "./api";
import { NetworkCards, renderCards } from "./NetworkCards";
import { cancelRouting } from "./edge-renderer";
import { graphStyle } from "./canvas-style";
import { fitGraph, layoutGraph, markSelection, settleNode, syncElements } from "./layout";

type Props = {
  nodes: NetworkNode[];
  edges: SemanticEdge[];
  selected: string | null;
  focusNode: { key: string } | null;
  onSelect: (key: string) => void;
  onDismiss: () => void;
  onOpen: (key: string) => void;
};

export default function NetworkCanvas({
  nodes,
  edges,
  selected,
  focusNode,
  onSelect,
  onDismiss,
  onOpen,
}: Props) {
  const [unrouted, setUnrouted] = useState(0);
  const container = useRef<HTMLDivElement>(null);
  const graph = useRef<Core | null>(null);
  const layer = useRef<HTMLDivElement>(null);
  const listeners = useRef({ onSelect, onOpen, onDismiss, selected });
  useEffect(() => {
    listeners.current = { onSelect, onOpen, onDismiss, selected };
  }, [onSelect, onOpen, onDismiss, selected]);

  useEffect(() => {
    const element = container.current;
    if (!element) return;
    const core = cytoscape({
      container: element,
      elements: [],
      style: graphStyle,
      minZoom: 0.07,
      maxZoom: 3,
      boxSelectionEnabled: false,
      autounselectify: true,
    });
    graph.current = core;
    core.on("routesready", () => setUnrouted(core.edges(".unrouted").length));
    core.on("render", () => {
      if (layer.current) renderCards(core, layer.current);
    });
    const selectable = "node.course, node.section";
    const select = ({ target }: EventObject) => listeners.current.onSelect(target.id());
    const open = ({ target }: EventObject) => listeners.current.onOpen(target.id());
    // Wait for single tap confirmation before the drawer resizes a double-tap target.
    core.on("onetap", selectable, select);
    let previous = { x: 0, y: 0 };
    core.on("grab", selectable, ({ target }) => {
      previous = { ...target.position() };
    });
    core.on("dragfree", selectable, ({ target }) => settleNode(core, target, previous));
    core.on("dbltap", selectable, open);
    core.on("tap", (event) => {
      if (event.target === core) listeners.current.onDismiss();
    });
    core.on("mouseover", selectable, ({ target }) => {
      markSelection(core, listeners.current.selected, target.id());
    });
    const clearHover = () => {
      if (core.nodes(".hovered").nonempty()) markSelection(core, listeners.current.selected);
    };
    core.on("mouseout", selectable, clearHover);
    element.addEventListener("pointerleave", clearHover);
    const observer = observeCanvas(core, element);
    return () => {
      observer.disconnect();
      element.removeEventListener("pointerleave", clearHover);
      core.removeListener("onetap", selectable, select);
      core.removeListener("dbltap", selectable, open);
      cancelRouting(core);
      core.destroy();
      graph.current = null;
    };
  }, []);

  useEffect(() => {
    if (graph.current) syncElements(graph.current, nodes, edges, selected);
  }, [nodes, edges, selected]);

  useEffect(() => {
    if (graph.current) markSelection(graph.current, selected);
  }, [nodes, edges, selected]);

  useEffect(() => {
    const core = graph.current;
    if (!core || !focusNode) return;
    const focus = core.getElementById(focusNode.key);
    if (focus.empty()) return;
    const { x, y } = focus.renderedPosition();
    const margin = 48;
    if (x < margin || y < margin || x > core.width() - margin || y > core.height() - margin) {
      core.center(focus);
    }
  }, [focusNode]);

  return (
    <>
      <div className="semantic-canvas" ref={container} role="img" aria-label="课程和章节关系图" />
      <NetworkCards nodes={nodes} layer={layer} />
      <div className="semantic-canvas-tools">
        {unrouted > 0 && (
          <p className="semantic-route-note" role="status">
            已隐藏 {unrouted} 条连线<span>，移动卡片或重置布局可重新绘制</span>
          </p>
        )}
        <CanvasZoom graph={graph} />
      </div>
    </>
  );
}

function observeCanvas(core: Core, element: HTMLDivElement) {
  let compact = element.clientWidth < 560;
  let width = element.clientWidth,
    height = element.clientHeight;
  const observer = new ResizeObserver(() => {
    core.resize();
    const nextCompact = element.clientWidth < 560;
    if (core.nodes().nonempty()) {
      if (core.zoom() !== core.scratch("fitZoom")) {
        core.panBy({
          x: (element.clientWidth - width) / 2,
          y: (element.clientHeight - height) / 2,
        });
      } else if (compact !== nextCompact && core.nodes(".placed").empty()) layoutGraph(core);
      else fitGraph(core);
    }
    compact = nextCompact;
    width = element.clientWidth;
    height = element.clientHeight;
  });
  observer.observe(element);
  return observer;
}

function CanvasZoom({ graph }: { graph: RefObject<Core | null> }) {
  function zoom(factor: number) {
    const core = graph.current;
    if (core) {
      const level = Math.max(core.minZoom(), Math.min(core.maxZoom(), core.zoom() * factor));
      core.zoom({
        level,
        renderedPosition: { x: core.width() / 2, y: core.height() / 2 },
      });
    }
  }

  return (
    <div className="semantic-zoom" role="group" aria-label="画布控制">
      <button type="button" aria-label="缩小" onClick={() => zoom(1 / 1.25)}>
        −
      </button>
      <button type="button" aria-label="放大" onClick={() => zoom(1.25)}>
        +
      </button>
      <button
        type="button"
        onClick={() => {
          if (graph.current) fitGraph(graph.current);
        }}
      >
        适应画布
      </button>
      <button
        type="button"
        onClick={() => {
          if (graph.current) layoutGraph(graph.current);
        }}
      >
        重置布局
      </button>
    </div>
  );
}
