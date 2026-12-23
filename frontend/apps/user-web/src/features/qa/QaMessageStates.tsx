import { NavigationIcon } from "@project2/ui/shell";
import { useQaSource } from "./QaSource";
import { qaErrorMessage } from "./api";
import type { QaSessionSnapshot } from "./types";
import { ArchiveReason } from "./workspace-utils";

export function QaWelcome({ emptySession }: { emptySession: boolean }) {
  const source = useQaSource();
  return (
    <section
      className={`qa-welcome${emptySession ? " qa-welcome-compact" : ""}`}
      aria-label={emptySession ? "空会话" : "新会话"}
    >
      {source ? (
        <>
          <span className="qa-source-tag">
            <NavigationIcon name={source.icon} />
            {source.label}
          </span>
          <h2>{source.title}</h2>
          {source.detail.length > 0 ? (
            <p className="qa-welcome-lead qa-source-path">
              {source.detail.map((text, index) => (
                <span key={index}>{text}</span>
              ))}
            </p>
          ) : null}
        </>
      ) : (
        <>
          <h2>有什么可以帮你？</h2>
          <p className="qa-welcome-lead">
            {emptySession
              ? "输入问题开始问答。"
              : "从课程资料提问，回答会标注引用来源，便于核对原文。"}
          </p>
        </>
      )}
    </section>
  );
}

export function QaArchivedBanner({ snapshot }: { snapshot: QaSessionSnapshot }) {
  return (
    <div className="qa-archived-banner" role="status">
      <div>
        <strong>会话已归档，仅可继续阅读。</strong>
        <p className="qa-archived-reason">
          <ArchiveReason reason={snapshot.archiveReason} />
          ，历史消息与引用仍可查看。
        </p>
      </div>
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
        <a href="/qa" className="button button-secondary button-sm">
          新建问答
        </a>
      </div>
    </div>
  );
}
