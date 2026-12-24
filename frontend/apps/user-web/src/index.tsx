import { PwaBoundary } from "./PwaBoundary";
import { StrictMode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import { createRoot } from "react-dom/client";
import { NotificationHost } from "@project2/ui/notifications";
import "@project2/account-ui/account-settings.css";
import { createAppRouter } from "./router";
import { CoursePage } from "./pages/CoursePage";
import { SectionPage } from "./pages/SectionPage";
import "@project2/ui/shell.css";
import "@project2/ui/course-markdown.css";
import "./styles.css";
import "./site.css";

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      staleTime: 30_000,
      refetchOnWindowFocus: false,
      refetchOnReconnect: false,
    },
  },
});

const router = createAppRouter(queryClient, { CoursePage, SectionPage });

const container = document.getElementById("root");
if (!container) {
  throw new Error("Missing application root");
}

createRoot(container).render(
  <StrictMode>
    <PwaBoundary>
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
        <NotificationHost />
      </QueryClientProvider>
    </PwaBoundary>
  </StrictMode>,
);
