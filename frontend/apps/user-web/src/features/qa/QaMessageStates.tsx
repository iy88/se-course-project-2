import { Link } from "@tanstack/react-router";
import { qaErrorMessage } from "./api";
import type { QaSessionSnapshot } from "./types";
import { ArchiveReason } from "./workspace-utils";

export function QaWelcome({ emptySession }: { emptySession: boolean }) {
  if (emptySession) {
    return (
      <section className="qa-welcome" aria-label="空会话">
        <h2>有什么可以帮你？</h2>
        <p className="muted">输入问题开始问答。</p>
      </section>
    );
  }
  return (
    <section className="qa-welcome" aria-label="新会话">
      <h2>有什么可以帮你？</h2>
      <p className="muted">输入问题，回答会按需引用课程资料；只有你本人可以看到自己的问答记录。</p>
      <ul className="qa-welcome-tips muted">
        <li>回答会标注引用的资料与位置，点击可查看来源。</li>
        <li>可以编辑问题、重新生成，并在历史版本间切换。</li>
        <li>文件或课程资料失效后，会话会转为只读归档。</li>
      </ul>
    </section>
  );
}

export function QaArchivedBanner({ snapshot }: { snapshot: QaSessionSnapshot }) {
  return (
    <div className="qa-archived-banner" role="status">
      <div>
        <strong>会话已归档，仅可继续阅读。</strong>
        <p className="muted">
          <ArchiveReason reason={snapshot.archiveReason} />
          ，历史消息与引用仍可查看。
        </p>
      </div>
      <Link to="/qa" search={{}} className="button button-sm">
        新建问答
      </Link>
    </div>
  );
}

export function QaLoadError({ error, onReload }: { error: unknown; onReload: () => void }) {
  return (
    <div className="qa-center-status" role="alert">
      <p>{qaErrorMessage(error)}</p>
      <div className="qa-center-actions">
        <button type="button" className="button button-sm" onClick={onReload}>
          重试
        </button>
        <Link to="/qa" search={{}} className="button button-secondary button-sm">
          新建问答
        </Link>
      </div>
    </div>
  );
}
