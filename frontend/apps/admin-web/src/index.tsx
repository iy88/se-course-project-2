import { NotificationHost } from "@project2/ui/notifications";
import "@project2/account-ui/account-settings.css";
import { StrictMode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import { createRoot } from "react-dom/client";
import { createAppRouter } from "./router";
import { CourseAdminPage } from "./pages/CourseAdminPage";
import { MaterialsPage } from "./pages/MaterialsPage";
import { FeedbackPage } from "./pages/FeedbackPage";
import { MaintenanceQueuePage } from "./pages/MaintenanceQueuePage";
import { NotificationsPage } from "./pages/NotificationsPage";
import { StatisticsFeedbackPage } from "./pages/StatisticsFeedbackPage";
import { StatisticsLearningPage } from "./pages/StatisticsLearningPage";
import { StatisticsModelUsagePage } from "./pages/StatisticsModelUsagePage";
import { StatisticsObjectsPage } from "./pages/StatisticsObjectsPage";
import { StatisticsOverviewPage } from "./pages/StatisticsOverviewPage";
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
  "/notifications": NotificationsPage,
  "/maintenance": MaintenanceQueuePage,
  "/courses": CourseAdminPage,
  "/materials": MaterialsPage,
  "/feedback": FeedbackPage,
  "/statistics": StatisticsOverviewPage,
  "/statistics/learning": StatisticsLearningPage,
  "/statistics/objects": StatisticsObjectsPage,
  "/statistics/feedback": StatisticsFeedbackPage,
  "/statistics/model-usage": StatisticsModelUsagePage,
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
