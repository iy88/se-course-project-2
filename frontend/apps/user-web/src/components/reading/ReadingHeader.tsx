import type { ReactNode } from "react";

type Props = {
  eyebrow?: string;
  title: string;
  lead?: string;
  actions?: ReactNode;
  onFeedbackChapter?: () => void;
};

export function ReadingFeedbackButton({ label, onClick }: { label: string; onClick: () => void }) {
  return (
    <button
      type="button"
      className="reading-action"
      aria-label={label}
      aria-haspopup="dialog"
      onClick={onClick}
    >
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <path d="M5 21V4c5-4 9 4 15 0v11c-6 4-10-4-15 0" />
      </svg>
    </button>
  );
}

/** Title block shared by the course home and the section reading page. */
export function ReadingHeader({ eyebrow, title, lead, actions, onFeedbackChapter }: Props) {
  return (
    <header className="reading-section-head">
      {eyebrow || onFeedbackChapter ? (
        <div className="reading-section-chapter">
          {eyebrow ?? "本章"}
          {onFeedbackChapter ? (
            <ReadingFeedbackButton label="反馈本章信息" onClick={onFeedbackChapter} />
          ) : null}
        </div>
      ) : null}
      <div className="reading-title-row">
        <h1>{title}</h1>
        {actions ? <div className="reading-actions">{actions}</div> : null}
      </div>
      {lead ? <p className="lead">{lead}</p> : null}
    </header>
  );
}
