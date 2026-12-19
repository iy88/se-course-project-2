import type { ReactNode } from "react";

type Props = {
  eyebrow?: string;
  title: string;
  lead?: string;
  actions?: ReactNode;
};

/** Title block shared by the course home and the section reading page. */
export function ReadingHeader({ eyebrow, title, lead, actions }: Props) {
  return (
    <header className="reading-section-head">
      {eyebrow ? <p className="reading-section-chapter">{eyebrow}</p> : null}
      <h1>{title}</h1>
      {lead ? <p className="lead">{lead}</p> : null}
      {actions ? <div className="reading-section-actions">{actions}</div> : null}
    </header>
  );
}
