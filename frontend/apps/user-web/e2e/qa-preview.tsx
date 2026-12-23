import { StrictMode, useState } from "react";
import { createRoot } from "react-dom/client";
import { QueryClient, QueryClientProvider, useQueryClient } from "@tanstack/react-query";
import {
  Outlet,
  RouterProvider,
  createRootRoute,
  createRoute,
  createRouter,
} from "@tanstack/react-router";
import "@project2/ui/shell.css";
import "../src/styles.css";
import "../src/site.css";
import { AnswerFeedbackAction } from "../src/features/feedback/AnswerFeedbackAction";
import { QuotaIndicator, invalidateQuota, useMyQuota } from "../src/features/account/quota";
import type { Identity } from "../src/identity";
import "../src/features/account/quota.css";

const admin = new URLSearchParams(window.location.search).get("admin") === "1";
const session = {
  issuedAt: "2026-12-07T02:00:00Z",
  absoluteExpiresAt: "2027-01-06T02:00:00Z",
  idleExpiresAt: "2026-12-14T02:00:00Z",
};
const identity = {
  accountId: "student",
  displayName: admin ? "示例管理员" : "示例学生",
  email: admin ? "admin@example.test" : "student@example.test",
  accessLevel: admin ? "ADMIN" : "STUDENT",
  role: admin ? "ADMIN" : "STUDENT",
  teacherQualificationStatus: admin ? "APPROVED" : "NONE",
  accountStatus: "ENABLED",
  revision: 1,
  session,
} as Identity;

function QuotaPreview() {
  const queryClient = useQueryClient();
  const query = useMyQuota(identity);
  return (
    <div>
      <QuotaIndicator
        view={query.data ?? null}
        admin={identity.accessLevel === "ADMIN"}
        loading={query.isFetching}
        failed={query.isError}
        onRefresh={() => void query.refetch()}
      />
      <button type="button" onClick={() => void invalidateQuota(queryClient, identity)}>
        生成结束
      </button>
    </div>
  );
}
function FeedbackPreview() {
  const [answerTarget, setAnswerTarget] = useState("version-1");
  const [disabled, setDisabled] = useState(false);
  const [modalOpen, setModalOpen] = useState(false);
  const [submitted, setSubmitted] = useState<string | null>(null);
  return (
    <div>
      <section aria-label="回答反馈">
        <AnswerFeedbackAction
          targetType="answer"
          targetId={answerTarget}
          disabled={disabled}
          onSubmitted={(feedbackId) => setSubmitted(feedbackId)}
        />
        <button type="button" onClick={() => setAnswerTarget("version-2")}>
          切换回答
        </button>
        {submitted ? <p role="status">已回调 {submitted}</p> : null}
      </section>
      <section aria-label="引用反馈">
        <AnswerFeedbackAction targetType="citation" targetId="citation-1" disabled={disabled} />
      </section>
      <button type="button" onClick={() => setModalOpen(true)}>
        打开反馈弹窗
      </button>
      {modalOpen ? (
        <div role="dialog" aria-label="反馈弹窗">
          <AnswerFeedbackAction
            targetType="answer"
            targetId="version-modal"
            disabled={disabled}
            onCancel={() => setModalOpen(false)}
          />
        </div>
      ) : null}
      <button type="button" onClick={() => setDisabled(true)}>
        归档
      </button>
    </div>
  );
}
function Preview() {
  return (
    <main>
      <h1>问答组件验收</h1>
      <QuotaPreview />
      <FeedbackPreview />
    </main>
  );
}
function FeedbackPlaceholder() {
  return <p>反馈详情</p>;
}
const rootRoute = createRootRoute({ component: () => <Outlet /> });
const indexRoute = createRoute({ getParentRoute: () => rootRoute, path: "/", component: Preview });
const feedbackRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/feedback/$feedbackId",
  component: FeedbackPlaceholder,
});
const router = createRouter({
  routeTree: rootRoute.addChildren([indexRoute, feedbackRoute]),
  defaultPreload: false,
});
const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false } },
});
const container = document.getElementById("root");
if (!container) throw new Error("Missing preview root");
createRoot(container).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
);
