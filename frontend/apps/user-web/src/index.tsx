import { StrictMode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { RouterProvider } from "@tanstack/react-router";
import { createRoot } from "react-dom/client";
import { Toaster } from "sonner";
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
      <Toaster
        position="top-center"
        duration={3000}
        richColors
        closeButton
        containerAriaLabel="通知"
        toastOptions={{ closeButtonAriaLabel: "关闭通知" }}
      />
    </QueryClientProvider>
  </StrictMode>,
);
