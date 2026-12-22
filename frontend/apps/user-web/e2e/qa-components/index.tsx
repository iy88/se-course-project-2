import { StrictMode, useState } from "react";
import { createRoot } from "react-dom/client";
import type { QaAttachmentView, QaCitationView } from "@project2/api-client";
import "@project2/ui/shell.css";
import "../../src/styles.css";
import "../../src/site.css";
import { AttachmentPicker } from "../../src/features/qa/AttachmentPicker";
import { CitationMark } from "../../src/features/qa/CitationMark";
import { CitationPanel } from "../../src/features/qa/CitationPanel";
import { QaEntryLink } from "../../src/features/qa/QaEntryLink";
import "./preview.css";

const SESSION = "10000000-0000-4000-8000-000000000001";
const COURSE = "20000000-0000-4000-8000-000000000001";
const SECTION = "30000000-0000-4000-8000-000000000001";
const MATERIAL_VERSION = "40000000-0000-4000-8000-000000000001";
const ANSWER = "50000000-0000-4000-8000-000000000001";
const CITATION_ONE = "60000000-0000-4000-8000-000000000001";
const CITATION_TWO = "60000000-0000-4000-8000-000000000002";
const CITATION_THREE = "60000000-0000-4000-8000-000000000003";
const ATTACHMENT_ONE = "70000000-0000-4000-8000-000000000001";
const ATTACHMENT_TWO = "70000000-0000-4000-8000-000000000002";

const initialAttachments: QaAttachmentView[] = [
  {
    attachmentId: ATTACHMENT_ONE,
    filename: "线性表课堂笔记.pdf",
    mediaType: "application/pdf",
    sizeBytes: 1832144,
    expiresAt: "2026-12-22T09:30:00Z",
    availability: "AVAILABLE",
  },
  {
    attachmentId: ATTACHMENT_TWO,
    filename: "习题草稿.png",
    mediaType: "image/png",
    sizeBytes: 284120,
    expiresAt: "2026-12-21T00:00:00Z",
    availability: "EXPIRED",
  },
];

const citations: QaCitationView[] = [
  {
    citationId: CITATION_ONE,
    answerVersionId: ANSWER,
    materialId: "80000000-0000-4000-8000-000000000001",
    materialVersionId: MATERIAL_VERSION,
    materialFileId: "90000000-0000-4000-8000-000000000001",
    titleSnapshot: "线性表讲义",
    fileNameSnapshot: "linear-list.pdf",
    courseTitleSnapshot: "数据结构",
    locators: [{ unitRef: "p=18", start: 120, end: 348 }],
    availability: "AVAILABLE",
    ordinal: 1,
  },
  {
    citationId: CITATION_TWO,
    answerVersionId: ANSWER,
    materialId: "80000000-0000-4000-8000-000000000002",
    materialVersionId: "40000000-0000-4000-8000-000000000002",
    materialFileId: "90000000-0000-4000-8000-000000000002",
    titleSnapshot: "顺序表补充材料",
    fileNameSnapshot: "sequence-list-supplement.pdf",
    courseTitleSnapshot: "数据结构",
    locators: [{ unitRef: "p=4", start: null, end: null }],
    availability: "UNAVAILABLE",
    ordinal: 2,
  },
  {
    citationId: CITATION_THREE,
    answerVersionId: ANSWER,
    materialId: "80000000-0000-4000-8000-000000000003",
    materialVersionId: "40000000-0000-4000-8000-000000000003",
    materialFileId: "90000000-0000-4000-8000-000000000003",
    titleSnapshot: "链表练习",
    fileNameSnapshot: "linked-list-exercises.pdf",
    locators: [
      { unitRef: "p=7", start: 10, end: 90 },
      { unitRef: "p=9", start: 0, end: 42 },
    ],
    availability: "UNKNOWN",
    ordinal: 3,
  },
];

function Preview() {
  const [attachments, setAttachments] = useState<QaAttachmentView[]>(initialAttachments);
  const [busy, setBusy] = useState(false);
  const [selectedCitation, setSelectedCitation] = useState(CITATION_ONE);
  const [panelOpen, setPanelOpen] = useState(true);
  const [feedback, setFeedback] = useState<string | null>(null);

  return (
    <div className="qa-preview-page">
      <header className="qa-preview-header">
        <div>
          <p className="qa-preview-eyebrow">数据结构 · 第 3 节 线性表</p>
          <h1>课程问答</h1>
        </div>
        <div className="qa-preview-header-actions">
          <QaEntryLink courseId={COURSE} sectionId={SECTION} label="就本节提问" />
        </div>
      </header>

      <main className="qa-preview-layout">
        <section className="qa-preview-main" aria-label="问答内容">
          <article className="qa-preview-question">
            <p className="qa-preview-label">我的问题</p>
            <p>顺序表的插入和删除平均要移动多少个元素？能结合讲义里的例子说明吗？</p>
            <div className="qa-preview-attachments">
              {attachments.map((attachment) => (
                <span key={attachment.attachmentId} className="qa-preview-attachment-pill">
                  {attachment.filename}
                </span>
              ))}
            </div>
          </article>

          <article className="qa-preview-answer">
            <p className="qa-preview-label">回答</p>
            <p>
              在顺序表中，插入和删除的主要开销来自元素移动。若在表头操作，需要移动接近 n
              个元素；在表尾操作时几乎不需要移动。
              <CitationMark
                citationId={citations[0].citationId}
                label="1"
                onSelect={(citationId) => {
                  setSelectedCitation(citationId);
                  setPanelOpen(true);
                }}
              />
              讲义里用长度为 8 的顺序表演示了在位置 3 插入时移动 5 个元素的过程。
              <CitationMark
                citationId={citations[1].citationId}
                label="2"
                onSelect={(citationId) => {
                  setSelectedCitation(citationId);
                  setPanelOpen(true);
                }}
              />
            </p>
            <p className="qa-preview-muted">
              平均移动次数约为 n/2，因此顺序表更适合查找，链表更适合频繁在中间插入或删除。
              <CitationMark
                citationId={citations[2].citationId}
                label="3"
                onSelect={(citationId) => {
                  setSelectedCitation(citationId);
                  setPanelOpen(true);
                }}
              />
            </p>
            {panelOpen ? null : (
              <button type="button" className="button button-sm" onClick={() => setPanelOpen(true)}>
                查看引用资料
              </button>
            )}
          </article>

          <form
            className="qa-preview-composer"
            onSubmit={(event) => {
              event.preventDefault();
              setFeedback("已确认附件会随问题一起提交；未确认的附件不会进入请求。");
            }}
          >
            <label className="qa-preview-label" htmlFor="qa-preview-input">
              继续提问
            </label>
            <textarea
              id="qa-preview-input"
              rows={3}
              defaultValue="链表的插入为什么不需要移动元素？"
            />
            <AttachmentPicker
              sessionId={SESSION}
              disabled={false}
              value={attachments}
              onChange={setAttachments}
              onBusyChange={setBusy}
            />
            {busy ? (
              <p className="qa-preview-muted" role="status">
                正在上传附件，确认完成后才会加入问题。
              </p>
            ) : null}
            {feedback ? (
              <p className="qa-preview-muted" role="status">
                {feedback}
              </p>
            ) : null}
            <div className="qa-preview-composer-actions">
              <button type="submit" className="button">
                发送
              </button>
            </div>
          </form>

          <div className="qa-preview-entries">
            <span className="qa-preview-label">从其他入口进入问答</span>
            <div className="qa-entry-row">
              <QaEntryLink courseId={COURSE} />
              <QaEntryLink courseId={COURSE} sectionId={SECTION} />
              <QaEntryLink courseId={COURSE} materialVersionId={MATERIAL_VERSION} />
            </div>
          </div>
        </section>

        {panelOpen ? (
          <aside className="qa-preview-side" aria-label="引用资料侧栏">
            <CitationPanel
              sessionId={SESSION}
              answerVersionId={ANSWER}
              citations={citations}
              selectedCitationId={selectedCitation}
              onSelect={setSelectedCitation}
              onClose={() => setPanelOpen(false)}
              onFeedback={(citation) => setFeedback(`已选择反馈引用：${citation.titleSnapshot}`)}
              onRetry={() => setFeedback("已重新检查引用资料状态。")}
            />
            {feedback ? (
              <p className="qa-preview-muted" role="status">
                {feedback}
              </p>
            ) : null}
          </aside>
        ) : null}
      </main>
    </div>
  );
}

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <Preview />
  </StrictMode>,
);
