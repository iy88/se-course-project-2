import type { NetworkNode } from "./use-category-colors";
import { lazy, Suspense, useState } from "react";
import type { SemanticEdge, SemanticGraph } from "./api";
import { NetworkBackLink } from "./NetworkBackLink";
import type { Pick } from "./NetworkDetails";

type Props = {
  courseId?: string;
  availability: SemanticGraph["networkAvailability"];
  nodes: NetworkNode[];
  edges: SemanticEdge[];
  selection: string | null;
  focusNode: { key: string } | null;
  embedded: boolean;
  filtered: boolean;
  dismiss: () => void;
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
  embedded,
  filtered,
  dismiss,
  pick,
  open,
}: Props) {
  const [Canvas] = useState(() => lazy(() => import("./NetworkCanvas")));
  return (
    <div className="semantic-stage" data-size={nodes.length <= 2 ? "small" : undefined}>
      {nodes.length ? (
        <Suspense
          fallback={
            <div className="semantic-stage-state" role="status">
              正在绘制知识网络…
            </div>
          }
        >
          <Canvas
            nodes={nodes}
            edges={edges}
            selected={selection}
            focusNode={focusNode}
            onSelect={pick}
            onDismiss={dismiss}
            onOpen={open}
          />
        </Suspense>
      ) : filtered ? (
        <div className="semantic-stage-state" role="status">
          当前没有匹配的关联，可从节点列表选择课程或调整筛选。
        </div>
      ) : (
        <EmptyNetwork embedded={embedded} availability={availability} courseId={courseId} />
      )}
    </div>
  );
}

function EmptyNetwork({ availability, courseId, embedded }: EmptyNetworkProps) {
  const updating = availability === "UPDATING";
  return (
    <div className="semantic-stage-state">
      <div className="semantic-stage-message" role={updating ? "status" : undefined}>
        <div className="back-heading">
          {!embedded && <NetworkBackLink courseId={courseId} />}
          <h2>{updating ? "知识网络正在准备" : "暂无可浏览的知识网络"}</h2>
        </div>
        <p>
          {updating ? "正在计算课程关系，稍后可返回查看。" : "当前范围内还没有可浏览的课程关系。"}
        </p>
      </div>
    </div>
  );
}

type EmptyNetworkProps = {
  embedded: boolean;
  availability: Props["availability"];
  courseId?: string;
};
