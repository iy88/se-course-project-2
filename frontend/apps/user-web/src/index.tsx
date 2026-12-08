import { StrictMode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import { createRoot } from "react-dom/client";
import { NotificationHost } from "@project2/ui/notifications";
import { createAppRouter } from "./router";
import "./styles.css";
import "./site.css";
import "./features/account/account.css";

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      staleTime: 30_000,
      refetchOnWindowFocus: false,
    },
  },
});

const router = createAppRouter(queryClient);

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
