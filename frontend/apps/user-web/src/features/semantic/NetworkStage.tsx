import { lazy, Suspense } from "react";
import type { SemanticEdge, SemanticGraph, SemanticNode } from "./api";
import { NetworkBackLink } from "./NetworkBackLink";
import type { Pick } from "./NetworkDetails";

const Canvas = lazy(() => import("./NetworkCanvas"));

type Props = {
  courseId?: string;
  availability: SemanticGraph["networkAvailability"];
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
  availability,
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
        <EmptyNetwork availability={availability} courseId={courseId} />
      )}
    </div>
  );
}

function EmptyNetwork({ availability, courseId }: EmptyNetworkProps) {
  const updating = availability === "UPDATING";
  return (
    <div className="semantic-stage-state">
      <div className="semantic-stage-message" role={updating ? "status" : undefined}>
        <div className="back-heading">
          <NetworkBackLink courseId={courseId} />
          <h2>{updating ? "知识网络正在准备" : "暂无可浏览的知识网络"}</h2>
        </div>
        <p>
          {updating ? "正在计算课程关系，稍后可返回查看。" : "当前范围内还没有可浏览的课程关系。"}
        </p>
      </div>
    </div>
  );
}

type EmptyNetworkProps = { availability: Props["availability"]; courseId?: string };
