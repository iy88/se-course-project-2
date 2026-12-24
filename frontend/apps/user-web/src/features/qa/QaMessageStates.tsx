import { NavigationIcon } from "@project2/ui/shell";
import { useQaSource } from "./QaSource";
import { qaErrorMessage } from "./api";

export function QaWelcome() {
  const source = useQaSource();
  return (
    <section className="qa-welcome" aria-label="新会话">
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
          <svg className="qa-welcome-book" viewBox="0 0 64 48" fill="none" aria-hidden="true">
            <path d="M3 11h58v31H3z" fill="#cfdeff" />
            <path d="M32 44Q20 37 7 39V6q14-2 25 5" fill="#417bf0" />
            <path d="M32 44q12-7 25-5V6q-14-2-25 5" fill="#1754c8" />
            <path
              d="M14 16q6 0 11 3m-11 5q6 0 11 3m14-8q5-3 11-3m-11 11q5-3 11-3"
              stroke="white"
              strokeWidth="2.5"
              strokeLinecap="round"
            />
          </svg>
          <h2>有什么可以帮你？</h2>
          <p className="qa-welcome-lead">结合课程资料或附件提问，点击引用可查看原文。</p>
        </>
      )}
    </section>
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
