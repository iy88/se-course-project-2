import { useState } from "react";
import { createRoot } from "react-dom/client";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createRootRoute, createRouter, RouterProvider } from "@tanstack/react-router";
import { AnswerFeedbackAction } from "../src/features/feedback/AnswerFeedbackAction";
import { SidebarQuota, invalidateQuota } from "../src/features/account/quota";
import "@project2/ui/shell.css";
import "../src/styles.css";
import "../src/site.css";
const client = new QueryClient();
const identity = {
  accountId: "student",
  accessLevel: "PENDING_TEACHER",
  session: { issuedAt: "2026-12-19T00:00:00Z" },
};
function Preview() {
  const [version, setVersion] = useState("version-1");
  const [disabled, setDisabled] = useState(false);
  const [dialog, setDialog] = useState(false);
  const [receipt, setReceipt] = useState("");
  return (
    <main style={{ maxWidth: "54rem", margin: "1rem auto", padding: "1rem" }}>
      <section className="panel">
        <h2>回答反馈</h2>
        <p>弹性碰撞中动量和动能均守恒。</p>
        <div style={{ display: "grid", gap: "1rem", justifyItems: "stretch" }}>
          <AnswerFeedbackAction
            targetType="answer"
            targetId={version}
            disabled={disabled}
            onSubmitted={setReceipt}
          />
          <AnswerFeedbackAction
            targetType="citation"
            targetId="citation-1"
            disabled={disabled}
            onSubmitted={setReceipt}
          />
        </div>
        {dialog ? (
          <div role="dialog" aria-label="工作区反馈">
            <AnswerFeedbackAction
              targetType="answer"
              targetId={version}
              onCancel={() => setDialog(false)}
            />
          </div>
        ) : null}
        <p>{receipt}</p>
      </section>
      <SidebarQuota identity={identity} />
      <footer className="actions">
        <button disabled={disabled} onClick={() => setDialog(true)}>
          打开反馈弹窗
        </button>
        <button onClick={() => setVersion("version-2")}>切换回答</button>
        <button onClick={() => setDisabled(true)}>归档</button>
        <button onClick={() => void invalidateQuota(client, identity)}>生成结束</button>
      </footer>
    </main>
  );
}
const router = createRouter({ routeTree: createRootRoute({ component: Preview }) });
createRoot(document.getElementById("root")).render(
  <QueryClientProvider client={client}>
    <RouterProvider router={router} />
  </QueryClientProvider>,
);
