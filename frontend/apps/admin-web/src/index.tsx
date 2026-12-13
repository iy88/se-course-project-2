import { NotificationHost } from "@project2/ui/notifications";
import "@project2/account-ui/account-settings.css";
import { StrictMode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import { createRoot } from "react-dom/client";
import { createAppRouter } from "./router";
import { FeedbackPage } from "./pages/FeedbackPage";
import { ModelUsagePage } from "./pages/ModelUsagePage";
import { StatisticsPage } from "./pages/StatisticsPage";
import "@project2/ui/shell.css";
import "./app.css";

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      staleTime: 30_000,
      refetchOnWindowFocus: false,
    },
  },
});

const router = createAppRouter(queryClient, {
  "/feedback": FeedbackPage,
  "/model-usage": ModelUsagePage,
  "/statistics": StatisticsPage,
});

const container = document.getElementById("root");
if (!container) {
  throw new Error("Missing application root");
}

createRoot(container).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
      <NotificationHost />
    </QueryClientProvider>
  </StrictMode>,
);
