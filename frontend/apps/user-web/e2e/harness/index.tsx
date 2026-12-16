import { StrictMode, useState } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createRoot } from "react-dom/client";
import type { ConfirmedDraftMaterial } from "@project2/api-client";
import "@project2/account-ui/account-settings.css";
import "@project2/ui/shell.css";
import "../../src/styles.css";
import "../../src/site.css";
import { MaterialPicker } from "../../src/features/materials";

const COURSE_ID = "11111111-1111-4111-8111-111111111111";
const CONTENT_ID = "22222222-2222-4222-8222-222222222222";

/** Test-only host for the standalone picker; the course editor owns the real host. */
function PickerHarness() {
  const [open, setOpen] = useState(true);
  const [inserted, setInserted] = useState<ConfirmedDraftMaterial[]>([]);
  return (
    <main className="app-main">
      <section className="panel">
        <div className="panel-heading">
          <h1>资料选择组件验收</h1>
        </div>
        <p className="panel-hint">
          独立组件宿主：选择已有资料或上传新资料后，宿主接收稳定的逻辑文件身份。
        </p>
        <div className="actions">
          <button type="button" className="button button-primary" onClick={() => setOpen(true)}>
            打开资料选择
          </button>
        </div>
        {inserted.length === 0 ? (
          <p className="panel-hint">尚未插入资料。</p>
        ) : (
          <ul className="material-picker-list" aria-label="已插入资料">
            {inserted.map((file, index) => (
              <li key={`${file.logicalFileId}-${index}`} className="material-picker-row">
                <div className="material-picker-info">
                  <span className="material-picker-name">{file.fileName}</span>
                  <span className="material-picker-meta">逻辑文件 {file.logicalFileId}</span>
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>
      {open ? (
        <MaterialPicker
          courseId={COURSE_ID}
          contentId={CONTENT_ID}
          draftRevision={3}
          onInsert={(file) => setInserted((previous) => [...previous, file])}
          onDismiss={() => setOpen(false)}
        />
      ) : null}
    </main>
  );
}

const queryClient = new QueryClient({
  defaultOptions: {
    queries: { retry: false, staleTime: 30_000, refetchOnWindowFocus: false },
  },
});

const container = document.getElementById("root");
if (!container) {
  throw new Error("Missing harness root");
}

createRoot(container).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <PickerHarness />
    </QueryClientProvider>
  </StrictMode>,
);
