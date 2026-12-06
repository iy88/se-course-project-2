import { createRoot } from "react-dom/client";

const container = document.getElementById("root");
if (!container) {
  throw new Error("Missing application root");
}

createRoot(container).render(
  <main>
    <h1>教学资料平台管理端</h1>
  </main>,
);
