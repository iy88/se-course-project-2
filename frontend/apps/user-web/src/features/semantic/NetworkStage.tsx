import { lazy, Suspense } from "react";
import type { SemanticEdge, SemanticNode } from "./api";
import { BrowseCourses } from "./BrowseCourses";
import type { Pick } from "./NetworkDetails";

const Canvas = lazy(() => import("./NetworkCanvas"));

type Props = {
  courseId?: string;
  nodes: SemanticNode[];
  edges: SemanticEdge[];
  selection: string | null;
  focusNode: { key: string } | null;
  resetKey: number;
  pick: Pick;
  open: Pick;
};

export function NetworkStage({
  courseId,
  nodes,
  edges,
  selection,
  focusNode,
  resetKey,
  pick,
  open,
}: Props) {
  return (
    <div className="semantic-stage">
      {nodes.length ? (
        <Suspense
          fallback={
            <div className="semantic-stage-state" role="status">
              正在绘制知识网络…
            </div>
          }
        >
          <Canvas
            key={resetKey}
            nodes={nodes}
            edges={edges}
            selected={selection}
            focusNode={focusNode}
            onSelect={pick}
            onOpen={open}
          />
        </Suspense>
      ) : (
        <div className="semantic-stage-state">
          <h2>知识网络正在准备</h2>
          <p>当前还没有可浏览的课程关系。</p>
          <BrowseCourses courseId={courseId} />
        </div>
      )}
    </div>
  );
}
